package com.niki914.zafiro.app.trigger

import com.niki914.zafiro.business.permission.SessionPermissions
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.media.AudioManager
import android.os.PowerManager
import android.os.SystemClock
import com.niki914.zafiro.api.Agent
import com.niki914.zafiro.api.AgentManager
import com.niki914.zafiro.api.model.AgentState
import com.niki914.zafiro.api.model.ApprovalRequest
import com.niki914.zafiro.api.model.TurnBlock
import com.niki914.zafiro.api.model.TurnOutcome
import com.niki914.zafiro.api.model.isRunning
import com.niki914.zafiro.app.MainActivity
import com.niki914.zafiro.app.mesh.Mesh
import com.niki914.zafiro.app.parallel.ParallelTasks
import com.niki914.zafiro.app.parallel.ShiftRequest
import com.niki914.zafiro.app.watch.BriefTopic
import com.niki914.zafiro.app.watch.shiftBrief
import java.util.Locale
import com.niki914.zafiro.app.parallel.TaskRoute
import com.niki914.zafiro.app.parallel.TaskRouting
import com.niki914.zafiro.app.R
import com.niki914.zafiro.service.requireService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

internal data class VoiceState(
    val active: Boolean = false,
    val ready: Boolean = false,
    val english: Boolean = false,
    val bilingual: Boolean = false,
    val inputEnglish: Boolean = false,
    val precise: Boolean = false,
    val headset: Boolean = false,
    val dialogue: String = "",
    val spoken: String = "",
    val paused: Boolean = false,
    val download: Int? = null,
    val partial: String = "",
    val queued: String = "",
    val speaking: Boolean = false,
    val working: Boolean = false,
    val waitingApproval: Boolean = false,
    val error: Int? = null,
)

private const val HEADSET_START = "zephyr.voice.HEADSET_START"
private const val MAX_SESSION = 60 * 60 * 1000L
private const val IDLE_LIMIT = 10 * 60 * 1000L

internal fun voiceExpired(elapsed: Long, idle: Long, state: VoiceState, answering: Boolean): Boolean =
    elapsed >= MAX_SESSION ||
        (idle >= IDLE_LIMIT && !state.working && !state.speaking && !answering)

internal object LiveVoice {
    val state = MutableStateFlow(VoiceState())
    var overlayRequest = false
    var readBrief: (() -> Unit)? = null
    var ask: ((String) -> Boolean)? = null
    var announce: (suspend (String) -> Unit)? = null
    val levels = MutableStateFlow(List(7) { 0f })

    fun togglePause() {
        state.update {
            if (!it.active || !it.ready) it else it.copy(paused = !it.paused, partial = "")
        }
    }

    val shortcut = MutableStateFlow(false)
    val skipReply = MutableStateFlow(0L)
    var owner: Agent? = null
        private set

    fun start(context: Context, fromHeadset: Boolean = false) {
        if (state.value.active) return
        owner = requireService<AgentManager>().main
        state.value = VoiceState(active = true,
            english = context.getSharedPreferences("zephyr_voice", 0).getBoolean("english", false))
        try {
            val intent = Intent(context, LiveVoiceService::class.java)
            if (fromHeadset) intent.action = HEADSET_START
            context.startForegroundService(intent)
        } catch (_: RuntimeException) {
            clear(R.string.voice_mic_error)
        }
    }

    fun stop(context: Context) {
        context.stopService(Intent(context, LiveVoiceService::class.java))
        clear()
    }

    fun clear(error: Int? = null) {
        levels.value = List(7) { 0f }
        readBrief = null
        ask = null
        announce = null
        owner = null
        state.value = VoiceState(error = error)
    }
}

class LiveVoiceService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val manager get() = requireService<AgentManager>()
    private var session: Job? = null
    @Volatile private var playbackRef: PlaybackReference? = null
    private var speech: Job? = null
    private val audioGate = Mutex()
    private val questions = VoiceRequests()
    private val audioRoute by lazy { HeadsetRoute(applicationContext) }
    private val realtimeVoiceClient by lazy { RealtimeVoice(this, audioRoute) }
    private val answering get() = questions.answering
    private var refining = 0
    private val listening get() = when {
        state.value.paused -> R.string.voice_paused
        state.value.bilingual -> R.string.voice_listening_bilingual
        state.value.inputEnglish -> R.string.voice_listening_en
        else -> R.string.voice_listening
    }
    private fun skip() {
        questions.interrupt()
        speech?.cancel()
        if (playbackRef != null) {
            speaker?.stop()
            playbackRef = null
            state.update { it.copy(speaking = false) }
            if (!stopping) getSystemService(NotificationManager::class.java).notify(ID, notification(listening))
        }
    }
    private var piper: PiperVoice? = null
    private var speaker: VoiceReplies? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val state get() = LiveVoice.state
    private var lastInput = 0L
    private var lastReply = 0L
    private var failure: Int? = null
    private var stopping = false

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == PAUSE) {
            if (session == null) stopSelf() else LiveVoice.togglePause()
            return START_NOT_STICKY
        }
        if (intent?.action == SKIP) {
            if (session == null) stopSelf() else skip()
            return START_NOT_STICKY
        }
        if (intent?.action == STOP) {
            finishSession()
            return START_NOT_STICKY
        }
        if (session != null || stopping) return START_NOT_STICKY
        val fromHeadset = intent?.action == HEADSET_START
        val agent = LiveVoice.owner
        if (agent == null || agent !== manager.main || !SessionPermissions.canRecord(this) ||
            (fromHeadset && !VoiceOutput.read(this).assistantGesture)) {
            finishSession(R.string.voice_mic_error)
            return START_NOT_STICKY
        }
        try {
            val notifications = getSystemService(NotificationManager::class.java)
            notifications.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.voice_task_title), NotificationManager.IMPORTANCE_LOW))
            startForeground(ID, notification(R.string.voice_loading))
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Zephyr:voice").apply {
                    setReferenceCounted(false)
                    acquire(MAX_SESSION + 5000)
                }
            session = scope.launch {
                try {
                    withTimeoutOrNull(MAX_SESSION) { runSession(agent, fromHeadset) }
                    finishSession()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: HeadsetUnavailable) {
                    finishSession(R.string.voice_headset_missing)
                } catch (_: IOException) {
                    finishSession(R.string.voice_model_error)
                } catch (_: LinkageError) {
                    finishSession(R.string.voice_engine_error)
                } catch (_: Exception) {
                    finishSession(R.string.voice_mic_error)
                } finally {
                    speech?.cancel()
                    audioRoute.close()
                    realtimeVoiceClient.close()
                }
            }
        } catch (_: RuntimeException) {
            finishSession(R.string.voice_mic_error)
        }
        return START_NOT_STICKY
    }

    private suspend fun runSession(agent: Agent, fromHeadset: Boolean) = coroutineScope {
        val keyguard = getSystemService(KeyguardManager::class.java)
        fun restricted() = fromHeadset && (keyguard.isKeyguardLocked || keyguard.isDeviceLocked)
        if (fromHeadset) agent.warmup()
        val started = SystemClock.elapsedRealtime()
        val turns = VoiceTurns(agent)
        var epoch = 0
        var inputFocus: Job? = null
        // A child of the session, never of the microphone callback which must return immediately.
        fun duckMusic() = launch {
            val focus = SpeechFocus(this@LiveVoiceService)
            try {
                if (getSystemService(AudioManager::class.java).isMusicActive) {
                    focus.start()
                    delay(6000)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                // Some devices refuse audio focus while a call is active.
            } finally {
                focus.close()
            }
        }
        fun releaseInputFocus() {
            inputFocus?.cancel()
            inputFocus = null
        }
        launch {
            LiveVoice.skipReply.collect { if (state.value.speaking) skip() }
        }
        launch {
            manager.mainFlow.first { it !== agent }
            finishSession()
        }
        launch {
            var paused = false
            state.collect {
                if (it.paused || it.speaking) releaseInputFocus()
                if (paused != it.paused) {
                    paused = it.paused
                    if (paused) epoch++
                    lastInput = SystemClock.elapsedRealtime()
                    if (!it.speaking && it.ready) {
                        getSystemService(NotificationManager::class.java).notify(ID, notification(listening))
                    }
                }
            }
        }
        val english = state.value.english
        val audioPrefs = getSharedPreferences("zephyr_audio", 0)
        var realtime = audioPrefs.getBoolean("realtime_enabled", false)
        val realtimeModel = audioPrefs.getString("realtime_model", null)?.trim().orEmpty().ifBlank { "gpt-realtime" }
        val realtimeVoice = audioPrefs.getString("realtime_voice", null)?.trim().orEmpty().ifBlank { "marin" }
        val progress = VoiceProgress(english)
        val progressQuestions = setOf(
            "что ты делаешь", "что ты сейчас делаешь", "статус задачи", "что с задачей", "на каком ты этапе",
            "what are you doing", "task status", "how is the task going", "what step are you on",
        )
        fun startParallel(route: TaskRoute.Parallel): Boolean {
            val accepted = ParallelTasks.start(agent, route)
            if (accepted) {
                state.update { it.copy(dialogue = route.requests.joinToString(" · "), error = null) }
            } else state.update { it.copy(error = R.string.voice_parallel_failed) }
            return accepted
        }
        val dialogue = ParallelDialogue(agent, english) { original, priority ->
            !stopping && turns.matches(manager.main) &&
                startParallel(TaskRoute.Parallel(listOf(original), priority))
        }
        fun queue(text: String): Boolean {
            if (!turns.append(text)) {
                state.update { it.copy(error = R.string.voice_too_long) }
                return false
            }
            state.update { it.copy(queued = turns.pending) }
            return true
        }
        val voiceContext = createConfigurationContext(Configuration(resources.configuration).apply {
            setLocale(if (english) Locale.ENGLISH else Locale.forLanguageTag("ru"))
        })
        val unlockHint = voiceContext.getString(R.string.voice_assistant_unlock)
        val lockedDialogue = ParallelDialogue(agent, english, unlockHint = unlockHint)
        val briefFocus = BriefFocus()
        fun brief(topics: Set<BriefTopic>): Boolean {
            val text = shiftBrief(voiceContext, agent.conversation.value.id?.value, topics,
                SystemClock.elapsedRealtime()) ?: return false
            briefFocus.remember(topics, SystemClock.elapsedRealtime())
            if (state.value.speaking) skip()
            val ticket = questions.generation
            state.update { it.copy(dialogue = text, error = null) }
            launch { play(text, ticket = ticket) }
            return true
        }
        LiveVoice.readBrief = {
            if (!stopping && !restricted() && state.value.ready && !state.value.paused && turns.matches(manager.main)) {
                lastInput = SystemClock.elapsedRealtime()
                brief(emptySet())
            }
        }
        fun submit(input: String): Boolean {
            // An ASR boundary can split "do not" from "play music".
            if (turns.pending.isNotBlank() && transcriptWaitMs(turns.pending) > 0) return queue(input)
            val followUp = briefFocus.followUp(input, SystemClock.elapsedRealtime())
            if (followUp != null && brief(followUp)) return true
            val check = ShiftRequest.parse(input)
            if (check != null) {
                if (check.media != null && !startParallel(TaskRoute.Parallel(listOf(check.media)))) return false
                if (brief(check.topics)) return true
            }
            // An unconfigured check goes back to the chat without repeating the dispatched media key.
            val message = if (check?.media != null) check.question else input
            val busy = agent.status.value.isRunning || answering ||
                (spokenCommand(message) in progressQuestions && progress.description() != null)
            val route = TaskRouting.route(message, busy)
            val askRealtime = check == null && realtime && route == TaskRoute.Main && turns.pending.isEmpty() &&
                realtimeQuestion(message)
            return when (val selected = if (askRealtime) TaskRoute.Dialogue else route) {
                is TaskRoute.Parallel -> startParallel(selected)
                is TaskRoute.Deferred -> queue(selected.text)
                TaskRoute.Main -> queue(message)
                TaskRoute.Dialogue -> {
                    val sink = agent.liveInput
                    if (sink != null && TaskRouting.updatesCurrent(message)) {
                        val applied = sink(message)
                        if (applied) {
                            skip()
                            state.update { it.copy(dialogue = message, error = null) }
                        } else state.update { it.copy(error = R.string.voice_update_failed) }
                        return applied
                    }
                    val accepted = questions.enqueue(message, update = sink)
                    if (!accepted) state.update { it.copy(error = R.string.voice_queue_full) }
                    else state.update { it.copy(dialogue = message) }
                    accepted
                }
            }
        }
        LiveVoice.ask = { message ->
            val accepted = !stopping && !restricted() && state.value.ready && message.length <= 2000 && turns.matches(manager.main) &&
                submit(message)
            if (accepted) lastInput = SystemClock.elapsedRealtime()
            accepted
        }
        val models = VoiceModels(applicationContext)
        val precise = audioPrefs.getBoolean("precise_asr", false)
        val baseSize = VoiceModels.Pack.Speech.size + VoiceModels.Pack.English.size +
            (if (english) 0 else VoiceModels.Pack.Voice.size)
        val total = baseSize + if (precise) VoiceModels.Pack.Accurate.size else 0
        var processed = 0L
        suspend fun prepare(pack: VoiceModels.Pack) = if (fromHeadset) models.cached(pack) else try {
            models.prepare(pack) { progress ->
                val percent = ((processed * 100 + pack.size.toLong() * progress) / total).toInt()
                if (LiveVoice.owner === agent) state.update { it.copy(download = percent) }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A missing pack must not prevent listening with the other cached model.
            null
        } finally {
            processed += pack.size
        }
        // Keep decoder order independent of the reply voice, including close language scores.
        val russian = prepare(VoiceModels.Pack.Speech)
        val en = prepare(VoiceModels.Pack.English)
        val model = russian ?: en ?: throw IOException("No streaming speech model available")
        val alternate = if (russian != null) en else null
        if (!english) prepare(VoiceModels.Pack.Voice)?.let { voice ->
            val synthesizer = PiperVoice(this@LiveVoiceService, voice, audioRoute)
            piper = synthesizer
            // Native generation may outlive cancellation. Release only after all speech jobs exit.
            scope.coroutineContext[Job]!!.invokeOnCompletion { synthesizer.close() }
        }
        val accurate = if (precise) prepare(VoiceModels.Pack.Accurate) else null
        if (precise && accurate == null) state.update { it.copy(error = R.string.voice_refine_failed) }
        // Coroutine delays count uptime. A suspended phone can resume past the actual session limit.
        lastInput = SystemClock.elapsedRealtime()
        if (lastInput - started >= MAX_SESSION) return@coroutineScope finishSession()
        audioRoute.open(fromHeadset || VoiceOutput.read(applicationContext).headsetOnly) {
            finishSession(R.string.voice_headset_missing)
        }
        speaker = runCatching { VoiceReplies(applicationContext, english, audioRoute) }.getOrNull()
        LiveVoice.announce = { text ->
            while (!stopping && (answering || state.value.partial.isNotBlank() || (turns.pending.isNotBlank() && !agent.status.value.isRunning))) delay(120)
            if (!restricted() && turns.matches(manager.main)) play(text, watchUpdate = true)
        }
        launch {
            val latestTool = agent.conversation.map {
                it.turns.lastOrNull()?.blocks?.lastOrNull() as? TurnBlock.Tool
            }.distinctUntilChanged()
            val mainAction = combine(agent.status, latestTool) { status, tool ->
                VoiceAction.from(status, tool)
            }.distinctUntilChanged()
            val workerAction = combine(ParallelTasks.state, manager.activeStates) { tasks, states ->
                tasks.asSequence().filter {
                    it.owner === agent && it.status == "running" &&
                        (it.chat == null || it.chat == agent.conversation.value.id?.value)
                }.mapNotNull { task -> task.conversationId?.let { states[it] } }
                    .firstNotNullOfOrNull { VoiceAction.from(it) }
            }.distinctUntilChanged()
            combine(mainAction, workerAction) { main, worker -> main to worker }.collect { (main, worker) ->
                progress.update(main, worker, SystemClock.elapsedRealtime(), questions.generation)
            }
        }
        questions.start(this) { question, ticket, lockedAtInput, sink ->
            // Unlocking while a question is queued must never upgrade it to a tool request.
            val locked = lockedAtInput || restricted()
            val lane = if (locked) lockedDialogue else dialogue
            if (!turns.matches(manager.main)) return@start finishSession()
            val local = progress.description()
            if (local != null && spokenCommand(question) in progressQuestions) {
                if (ticket == questions.generation) {
                    state.update { it.copy(dialogue = "$question\n$local") }
                    agent.recordDialogue(question, local)
                    play(local, ticket = ticket)
                }
                return@start
            }
            if (realtime && ticket == questions.generation) {
                val reply = playRealtime(agent, ticket, question, lane.contextFor(question), realtimeModel, realtimeVoice)
                if (stopping || !turns.matches(manager.main) || ticket != questions.generation) return@start
                when (reply) {
                    is RealtimeReply.Spoken -> {
                        if (reply.transcript.isNotBlank()) lane.remember(question, reply.transcript)
                        lastReply = SystemClock.elapsedRealtime()
                        return@start
                    }
                    RealtimeReply.Interrupted -> return@start
                    RealtimeReply.Unavailable -> {
                        // One failing endpoint must not introduce a timeout on every subsequent turn.
                        realtime = false
                        state.update { it.copy(error = R.string.voice_realtime_fallback) }
                    }
                    RealtimeReply.Handoff -> Unit
                }
                if (locked && reply == RealtimeReply.Handoff) {
                    play(unlockHint, ticket = ticket)
                    return@start
                }
                if (!locked && !restricted() && !agent.status.value.isRunning && sink == null) {
                    queue(question)
                    return@start
                }
            }
            val parts = Channel<String>(Channel.UNLIMITED)
            val reader = launch {
                for (part in parts) if (ticket == questions.generation) play(part, ticket = ticket)
            }
            try {
                lane.reply(question, { text ->
                    if (ticket == questions.generation) state.update { it.copy(dialogue = text) }
                }, { part -> if (ticket == questions.generation) parts.trySend(part) }, update = sink,
                    current = { !stopping && !restricted() && ticket == questions.generation && turns.matches(manager.main) })
            } finally {
                parts.close()
            }
            reader.join()
            lastReply = SystemClock.elapsedRealtime()
        }
        launch {
            val observed = ParallelTasks.state.value.associate { it.id to it.status }.toMutableMap()
            ParallelTasks.state.collect { tasks ->
                observed.keys.retainAll(tasks.map { it.id }.toSet())
                for (task in tasks.filter { it.owner === agent }) {
                    if (observed.put(task.id, task.status) == task.status) continue
                    val player = !task.delegated && TaskRouting.player(task.title) != null
                    if (player && task.status == "done") continue
                    val notice = when (task.status) {
                        "approval" -> if (english) "A parallel task needs approval." else "Параллельная задача ждёт подтверждения."
                        "done", "failed" -> if (player && task.result.isNotBlank()) {
                            task.result
                        } else if (task.status == "done") {
                            if (english) "Parallel task complete." else "Параллельная задача завершена."
                        } else if (english) "Parallel task failed." else "Не удалось выполнить параллельную задачу."
                        else -> continue
                    }
                    launch {
                        val ticket = questions.generation
                        // Leave the microphone free for a second instruction before announcing a fast result.
                        delay(450)
                        while (answering || state.value.partial.isNotBlank() || refining > 0) delay(100)
                        if (turns.matches(manager.main) && ticket == questions.generation) {
                            state.update { it.copy(dialogue = notice) }
                            play(notice, watchUpdate = true, ticket = ticket)
                        }
                    }
                }
            }
        }
        launch {
            var wasRunning = agent.status.value.isRunning
            agent.status.distinctUntilChangedBy {
                if (it is AgentState.Idle || it is AgentState.WaitingApproval) it else null
            }.collectLatest { status ->
                val finished = wasRunning && status is AgentState.Idle
                wasRunning = status.isRunning
                val label = when {
                    status is AgentState.WaitingApproval -> when (status.request) {
                        ApprovalRequest.ScreenControlConsent -> R.string.shift_consent
                        ApprovalRequest.AppPatchConsent -> R.string.shift_patch
                        is ApprovalRequest.ToolExecution -> R.string.shift_approval
                    }
                    finished && (status as? AgentState.Idle)?.lastOutcome == TurnOutcome.Failed -> R.string.shift_task_failed
                    else -> return@collectLatest
                }
                // Cancel on a state change, e.g. if the user already approved on screen.
                delay(300)
                while (answering || state.value.paused || state.value.partial.isNotBlank() || refining > 0) delay(100)
                if (turns.matches(manager.main) && agent.status.value == status) {
                    play(voiceContext.getString(label), watchUpdate = true, ticket = questions.generation)
                }
            }
        }
        val narration = TurnNarration()
        val phrases = Channel<Pair<Long, String>>(Channel.UNLIMITED)
        var activeTurn = agent.status.value.isRunning
        var spokenTurn = agent.conversation.value.turns.lastOrNull()?.id
        var idleTurn = if (activeTurn) null else spokenTurn
        launch {
            for ((ticket, phrase) in phrases) {
                while (answering && ticket == questions.generation && !stopping) delay(50)
                if (!restricted() && ticket == questions.generation && turns.matches(manager.main) && !state.value.paused) {
                    play(phrase, ticket = ticket)
                }
            }
        }
        launch {
            combine(agent.status, agent.conversation) { _, _ -> Unit }.collect {
                val status = agent.status.value
                val chat = agent.conversation.value
                dialogue.focus()
                if (!turns.matches(manager.main)) return@collect finishSession()
                state.update { it.copy(working = status.isRunning, waitingApproval = status is AgentState.WaitingApproval) }
                val current = chat.turns.lastOrNull()
                val finished = activeTurn && !status.isRunning
                if (status.isRunning) {
                    // The running status can be published before the new user message.
                    if (current == null || current.id == idleTurn) return@collect
                    activeTurn = true
                    spokenTurn = current.id
                } else {
                    idleTurn = current?.id
                    if (finished) {
                        activeTurn = false
                        lastInput = SystemClock.elapsedRealtime()
                    }
                }
                // Messages recorded by side conversations while idle have already been spoken.
                if (current == null || current.id != spokenTurn || status is AgentState.Stopping) return@collect
                if (!status.isRunning && !(finished && (status as? AgentState.Idle)?.lastOutcome == TurnOutcome.Completed)) {
                    return@collect
                }
                val ticket = questions.generation
                for (phrase in narration.read(current, questions.interruptions, finished)) {
                    if (!state.value.paused) phrases.trySend(ticket to phrase)
                }
            }
        }
        launch {
            while (true) {
                delay(if (turns.pending.isEmpty()) 100 else 40)
                if (!turns.matches(manager.main)) return@launch finishSession()
                val now = SystemClock.elapsedRealtime()
                if (voiceExpired(now - started, now - maxOf(lastInput, lastReply), state.value, questions.busy)) {
                    return@launch finishSession()
                }
                val voice = state.value
                val ticket = questions.generation
                val cue = progress.take(now, ticket, available = voice.ready && !voice.paused &&
                    !voice.speaking && !voice.waitingApproval && !answering && !audioGate.isLocked &&
                    refining == 0 && voice.partial.isEmpty() && turns.pending.isEmpty() && now - lastInput >= 800)
                if (cue != null && VoiceOutput.read(applicationContext).narrateSteps) {
                    launch { play(cue, watchUpdate = true, ticket = ticket) }
                }
                if (refining > 0 || turns.pending.isEmpty() || state.value.partial.isNotEmpty() || state.value.speaking) continue
                val wait = transcriptWaitMs(turns.pending)
                if (now - lastInput < wait) continue
                if (turns.flush(manager.main) { startParallel(it) }) state.update { it.copy(queued = "") }
            }
        }
        fun dispatchFinal(text: String, lockedAtInput: Boolean) {
            if (stopping || state.value.paused || !turns.matches(manager.main)) return
            lastInput = SystemClock.elapsedRealtime()
            val command = stripWakeWord(text)
            if (command.isBlank()) return
            val normalized = spokenCommand(command)
            when (normalized) {
                "приостанови микрофон", "пауза микрофона", "pause the microphone", "pause microphone" -> return LiveVoice.togglePause()
                "сколько задач", "сколько активных задач", "how many tasks", "how many active tasks" -> {
                    val active = manager.activeStates.value.values.count { it.isRunning }
                    val watches = com.niki914.zafiro.app.watch.WatchService.tasks.values.count {
                        it.owner == agent.conversation.value.id?.value
                    }
                    val count = if (english) "Running tasks: $active. Watches in this chat: $watches."
                        else "Активных задач: $active. Наблюдений в этом чате: $watches."
                    state.update { it.copy(dialogue = count) }
                    launch { play(count) }
                    return
                }
                "выключи микрофон", "заверши голосовой чат", "останови запись", "отключи микрофон",
                "turn off the microphone", "turn off microphone", "stop recording", "end voice chat" -> return finishSession()
            }
            if (lockedAtInput || restricted()) {
                when {
                    TaskRouting.player(command) != null -> startParallel(TaskRoute.Parallel(listOf(command)))
                    TaskRouting.requestsPhone(command) -> launch { play(unlockHint, ticket = questions.generation) }
                    questions.enqueue(command, restricted = true) -> state.update { it.copy(dialogue = command) }
                    else -> state.update { it.copy(error = R.string.voice_queue_full) }
                }
                return
            }
            when (normalized) {
                "статус сети агентов", "сколько агентов в сети", "mesh status", "agent network status" -> {
                    val network = Mesh.state.value
                    val peers = if (network.connected) network.peers.size else 0
                    val waiting = network.inbox.count { it.pending }
                    val replies = network.inbox.count { it.id.startsWith("answer:") && it.kind == "result" }
                    val summary = if (english) "Connected peers: $peers. Pending approvals: $waiting. Replies: $replies."
                        else "Устройств на связи: $peers. Ждут подтверждения: $waiting. Ответов в ленте: $replies."
                    state.update { it.copy(dialogue = summary) }
                    launch { play(summary) }
                }
                "останови последнюю параллельную задачу", "stop the last parallel task" -> {
                    ParallelTasks.state.value.lastOrNull {
                        it.owner === agent && it.status in setOf("queued", "running", "approval")
                    }?.let { ParallelTasks.stop(it.id) }
                }
                "прочитай последний ответ", "повтори ответ", "повторяй ответ", "repeat the answer",
                "repeat your answer" -> launch { play(turns.answer()) }
                "останови задачу", "stop the task" -> {
                    // A previous phrase can still be in the offline decoder when Stop arrives.
                    epoch++
                    turns.clearPending()
                    state.update { it.copy(queued = "") }
                    agent.stop()
                }
                else -> {
                    val cleaned = cleanTranscript(command, state.value.inputEnglish)
                    if (submit(cleaned) && turns.pending.isNotBlank() && refining == 0 &&
                        !state.value.speaking && state.value.partial.isBlank() && transcriptWaitMs(turns.pending) == 0L &&
                        turns.flush(manager.main) { startParallel(it) }
                    ) state.update { it.copy(queued = "") }
                }
            }
        }

        // Keep microphone capture, endpoint detection and interruption live during the second pass.
        class Utterance(
            val first: String, val audio: FloatArray?, val sequence: Long, val epoch: Int, val locked: Boolean,
        )
        var lockedDuringSpeech = false
        var sequence = 0L
        val finals = Channel<Utterance>(4, onUndeliveredElement = { it.audio?.fill(0f) })
        var refinementAvailable = accurate != null
        if (accurate != null) launch {
            var decoder: VoiceRefinement? = null
            try {
                // Load the neural network concurrently with the streaming recognizers.
                // Keep ownership inside this coroutine so cancellation always frees native memory.
                try {
                    val threads = if (android.os.Build.DEVICE.equals("peridot", ignoreCase = true)) 3 else 2
                    withContext(Dispatchers.Default) {
                        decoder = VoiceRefinement(accurate, threads)
                    }
                    state.update { it.copy(precise = true) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    refinementAvailable = false
                    state.update { it.copy(error = R.string.voice_refine_failed) }
                }
                for (item in finals) {
                    var selected = item.first
                    val samples = item.audio
                    try {
                        val engine = decoder
                        if (samples != null && engine != null && item.epoch == epoch) {
                            selected = withContext(Dispatchers.Default) {
                                refinedText(item.first, engine.decode(samples))
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        state.update { it.copy(error = R.string.voice_refine_failed) }
                    } finally {
                        samples?.fill(0f)
                        refining--
                    }
                    if (item.sequence == sequence) state.update { it.copy(partial = "") }
                    if (item.epoch == epoch) dispatchFinal(selected, item.locked)
                }
            } finally {
                finals.cancel()
                decoder?.close()
            }
        }
        LocalSpeech(model).listen(
            route = audioRoute,
            playback = { playbackRef },
            paused = { state.value.paused },
            onLevel = { volume -> LiveVoice.levels.update { it.drop(1) + volume } },
            interrupt = { reference ->
                withContext(Dispatchers.Main.immediate) {
                    if (stopping || playbackRef !== reference) return@withContext false
                    skip()
                    true
                }
            },
            alternateModel = alternate,
            ready = { dual ->
                launch {
                    state.update { it.copy(
                        ready = true,
                        headset = audioRoute.selected,
                        download = null,
                        bilingual = dual,
                        inputEnglish = russian == null,
                        error = if (!dual) R.string.voice_bilingual_fallback else it.error,
                    ) }
                    getSystemService(NotificationManager::class.java).notify(ID, notification(listening))
                    val opening = VoiceOutput.read(applicationContext).opening(english)
                    if (opening.isNotBlank() && !state.value.paused && state.value.partial.isBlank() && sequence == 0L) {
                        play(opening, watchUpdate = true, ticket = questions.generation)
                    }
                }
            },
            refine = accurate != null,
        ) { text, final, audio ->
            withContext(Dispatchers.Main.immediate) {
                if (stopping || state.value.paused || state.value.speaking || !turns.matches(manager.main)) {
                    audio?.fill(0f)
                    return@withContext
                }
                lastInput = SystemClock.elapsedRealtime()
                sequence++
                val lockedAtInput = lockedDuringSpeech || restricted()
                lockedDuringSpeech = !final && lockedAtInput
                if (final || text.isBlank()) releaseInputFocus()
                if (!final) {
                    // One bounded request per utterance. Do not duck throughout hands-free listening
                    // or during the offline pass. Losing focus cancels only this child job.
                    if (inputFocus == null && text.count(Char::isLetter) >= 4) {
                        inputFocus = duckMusic()
                    }
                    state.update { it.copy(partial = text, error = null) }
                } else if (((!refinementAvailable || audio == null) && refining == 0) ||
                    spokenCommand(stripWakeWord(text)) in immediateVoiceCommands) {
                    audio?.fill(0f)
                    state.update { it.copy(partial = "") }
                    dispatchFinal(text, lockedAtInput)
                } else {
                    refining++
                    state.update { it.copy(partial = text, error = null) }
                    if (finals.trySend(Utterance(text, audio, sequence, epoch, lockedAtInput)).isFailure) {
                        refining--
                        audio?.fill(0f)
                        state.update { it.copy(partial = "", error = R.string.voice_queue_full) }
                    }
                }
            }
        }
    }

    private suspend fun playRealtime(
        agent: Agent, ticket: Long, question: String, prompt: String, model: String, voice: String,
    ): RealtimeReply = audioGate.withLock {
        fun valid() = !stopping && !state.value.paused && ticket == questions.generation &&
            LiveVoice.owner === agent && manager.main === agent
        if (!valid()) return@withLock RealtimeReply.Interrupted
        var result: RealtimeReply = RealtimeReply.Interrupted
        val job = scope.launch {
            var reference: PlaybackReference? = null
            try {
                result = realtimeVoiceClient.answer(agent.boundConfigId, model, voice, prompt) { text ->
                    withContext(Dispatchers.Main.immediate) {
                        if (!valid() || refining > 0 || state.value.partial.isNotBlank()) return@withContext false
                        val current = reference
                        if (current == null) {
                            reference = PlaybackReference(text)
                            playbackRef = reference
                            getSystemService(NotificationManager::class.java).notify(ID, notification(R.string.voice_speaking))
                        } else current.update(text)
                        state.update { it.copy(speaking = true, spoken = text, dialogue = "$question\n$text") }
                        true
                    }
                }
            } catch (_: HeadsetUnavailable) {
                finishSession(R.string.voice_headset_missing)
            } finally {
                if (reference != null && playbackRef === reference) {
                    playbackRef = null
                    state.update { it.copy(speaking = false) }
                    if (!stopping) getSystemService(NotificationManager::class.java).notify(ID, notification(listening))
                }
            }
        }
        speech = job
        try {
            while (job.isActive && valid()) delay(60)
            if (!valid()) job.cancel()
            job.join()
        } finally {
            job.cancel()
            speech = null
        }
        result
    }

    private suspend fun play(
        raw: String, watchUpdate: Boolean = false, ticket: Long? = null,
    ) = audioGate.withLock {
        val text = spokenText(raw)
        if (text.isBlank() || stopping) return@withLock
        while ((refining > 0 || state.value.partial.isNotBlank()) && !stopping) delay(80)
        if (ticket != null && ticket != questions.generation) return@withLock
        if (stopping || LiveVoice.owner !== manager.main) return@withLock
        val job = scope.launch {
            playbackRef = PlaybackReference(text)
            state.update { it.copy(speaking = true, partial = "", spoken = text) }
            getSystemService(NotificationManager::class.java).notify(ID, notification(R.string.voice_speaking))
            try {
                audioRoute.checkOutput()
                val played = try {
                    piper?.speak(text) == true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: HeadsetUnavailable) {
                    throw e
                } catch (_: RuntimeException) {
                    false
                }
                if (!played && speaker?.speak(text) != true) {
                    state.update { it.copy(error = R.string.voice_tts_error) }
                }
                delay(120)
            } catch (_: HeadsetUnavailable) {
                finishSession(R.string.voice_headset_missing)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                state.update { it.copy(error = R.string.voice_tts_error) }
            } finally {
                speaker?.stop()
                // An autonomous watch announcement must not renew microphone access.
                if (!watchUpdate) lastReply = SystemClock.elapsedRealtime()
                playbackRef = null
                state.update { it.copy(speaking = false) }
                if (!stopping) getSystemService(NotificationManager::class.java).notify(ID, notification(listening))
            }
        }
        speech = job
        try { job.join() } finally { job.cancel(); speech = null }
    }

    private fun notification(label: Int): Notification {
        val stop = PendingIntent.getService(this, 1, Intent(this, LiveVoiceService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(getString(R.string.voice_task_title))
            .setContentText(getString(label))
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .apply {
                if (state.value.ready) {
                    val pause = PendingIntent.getService(this@LiveVoiceService, 4,
                        Intent(this@LiveVoiceService, LiveVoiceService::class.java).setAction(PAUSE), PendingIntent.FLAG_IMMUTABLE)
                    val pauseText = if (state.value.paused) R.string.voice_resume else R.string.voice_pause
                    addAction(Notification.Action.Builder(null, getString(pauseText), pause).build())
                }
                if (label == R.string.voice_speaking) {
                    val skip = PendingIntent.getService(this@LiveVoiceService, 3,
                        Intent(this@LiveVoiceService, LiveVoiceService::class.java).setAction(SKIP), PendingIntent.FLAG_IMMUTABLE)
                    addAction(Notification.Action.Builder(null, getString(R.string.voice_skip), skip).build())
                }
            }
            .addAction(Notification.Action.Builder(null, getString(R.string.voice_stop), stop).build())
            .build()
    }

    private fun finishSession(error: Int? = null) {
        if (stopping) return
        stopping = true
        failure = error
        session?.cancel()
        speech?.cancel()
        stopSelf()
    }

    override fun onDestroy() {
        stopping = true
        scope.cancel()
        realtimeVoiceClient.close()
        speaker?.close()
        wakeLock?.takeIf { it.isHeld }?.release()
        LiveVoice.clear(failure)
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private companion object {
        const val SKIP = "zephyr.voice.SKIP"
        const val PAUSE = "zephyr.voice.PAUSE"
        const val STOP = "zephyr.voice.STOP"
        const val CHANNEL = "zephyr_live_voice"
        const val ID = 42017
    }
}
