package com.niki914.zafiro.app.trigger

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.PowerManager
import android.os.SystemClock
import com.niki914.zafiro.api.Agent
import com.niki914.zafiro.api.AgentManager
import com.niki914.zafiro.api.model.AgentState
import com.niki914.zafiro.api.model.TurnOutcome
import com.niki914.zafiro.api.model.isRunning
import com.niki914.zafiro.app.MainActivity
import com.niki914.zafiro.app.mesh.Mesh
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

internal data class VoiceState(
    val active: Boolean = false,
    val ready: Boolean = false,
    val english: Boolean = false,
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

private const val MAX_SESSION = 60 * 60 * 1000L
private const val IDLE_LIMIT = 10 * 60 * 1000L

internal fun voiceExpired(elapsed: Long, idle: Long, state: VoiceState, answering: Boolean): Boolean =
    elapsed >= MAX_SESSION ||
        (idle >= IDLE_LIMIT && !state.working && !state.speaking && !answering)

internal object LiveVoice {
    val state = MutableStateFlow(VoiceState())
    var overlayRequest = false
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

    fun start(context: Context) {
        if (state.value.active) return
        owner = requireService<AgentManager>().main
        state.value = VoiceState(active = true,
            english = context.getSharedPreferences("zephyr_voice", 0).getBoolean("english", false))
        try {
            context.startForegroundService(Intent(context, LiveVoiceService::class.java))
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
    private var answering = false
    private var skipSequence = 0L
    private val listening get() = when {
        state.value.paused -> R.string.voice_paused
        state.value.english -> R.string.voice_listening_en
        else -> R.string.voice_listening
    }
    private fun skip() {
        skipSequence++
        speech?.cancel()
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
        val agent = LiveVoice.owner
        if (agent == null || agent !== manager.main || checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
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
                    withTimeoutOrNull(MAX_SESSION) { runSession(agent) }
                    finishSession()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: IOException) {
                    finishSession(R.string.voice_model_error)
                } catch (_: LinkageError) {
                    finishSession(R.string.voice_engine_error)
                } catch (_: Exception) {
                    finishSession(R.string.voice_mic_error)
                }
            }
        } catch (_: RuntimeException) {
            finishSession(R.string.voice_mic_error)
        }
        return START_NOT_STICKY
    }

    private suspend fun runSession(agent: Agent) = coroutineScope {
        val started = SystemClock.elapsedRealtime()
        val turns = VoiceTurns(agent)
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
                if (paused != it.paused) {
                    paused = it.paused
                    lastInput = SystemClock.elapsedRealtime()
                    if (!it.speaking && it.ready) {
                        getSystemService(NotificationManager::class.java).notify(ID, notification(listening))
                    }
                }
            }
        }
        val english = state.value.english
        val dialogue = ParallelDialogue(agent, english)
        val questions = Channel<String>(8)
        LiveVoice.ask = { message ->
            val accepted = !stopping && state.value.ready && message.length <= 2000 && turns.matches(manager.main) &&
                questions.trySend(message).isSuccess
            if (accepted) lastInput = SystemClock.elapsedRealtime()
            accepted
        }
        val models = VoiceModels(applicationContext)
        val model = models.prepare(if (english) VoiceModels.Pack.English else VoiceModels.Pack.Speech) { progress ->
            if (LiveVoice.owner === agent) state.update { it.copy(download = if (english) progress else progress * 53 / 100) }
        }
        if (!english) try {
            val voice = models.prepare(VoiceModels.Pack.Voice) { progress ->
                if (LiveVoice.owner === agent) state.update { it.copy(download = 53 + progress * 47 / 100) }
            }
            piper = PiperVoice(voice)
        } catch (_: IOException) {
            // Android offline TTS remains available if only the optional voice failed to download.
        }
        // Coroutine delays count uptime. A suspended phone can resume past the actual session limit.
        lastInput = SystemClock.elapsedRealtime()
        if (lastInput - started >= MAX_SESSION) return@coroutineScope finishSession()
        speaker = runCatching { VoiceReplies(applicationContext, english) }.getOrNull()
        LiveVoice.announce = { text ->
            while (!stopping && (answering || state.value.partial.isNotBlank() || (turns.pending.isNotBlank() && !agent.status.value.isRunning))) delay(120)
            if (turns.matches(manager.main)) play(text, watchUpdate = true)
        }
        launch {
            for (question in questions) {
                if (!turns.matches(manager.main)) return@launch finishSession()
                answering = true
                try {
                    val sequence = skipSequence
                    val parts = Channel<String>(Channel.UNLIMITED)
                    val reader = launch {
                        for (part in parts) if (sequence == skipSequence) play(part)
                    }
                    try {
                        dialogue.reply(question, { text -> state.update { it.copy(dialogue = text) } },
                            { part -> parts.trySend(part) })
                    } finally {
                        parts.close()
                    }
                    reader.join()
                } finally {
                    lastReply = SystemClock.elapsedRealtime()
                    answering = false
                }
            }
        }
        var activeTurn = agent.status.value.isRunning
        var taskIndex = agent.conversation.value.turns.lastIndex
        launch {
            agent.status.collect { status ->
                if (!turns.matches(manager.main)) return@collect finishSession()
                state.update { it.copy(working = status.isRunning, waitingApproval = status is AgentState.WaitingApproval) }
                if (status.isRunning) {
                    activeTurn = true
                    taskIndex = agent.conversation.value.turns.lastIndex
                } else if (activeTurn) {
                    activeTurn = false
                    lastInput = SystemClock.elapsedRealtime()
                    if ((status as AgentState.Idle).lastOutcome == TurnOutcome.Completed) {
                        val answer = turns.answer(taskIndex)
                        launch {
                            while (answering || state.value.partial.isNotBlank()) delay(100)
                            if (!agent.status.value.isRunning && turns.matches(manager.main)) play(answer)
                        }
                    }
                }
            }
        }
        launch {
            while (true) {
                delay(100)
                if (!turns.matches(manager.main)) return@launch finishSession()
                val now = SystemClock.elapsedRealtime()
                if (voiceExpired(now - started, now - maxOf(lastInput, lastReply), state.value, answering)) {
                    return@launch finishSession()
                }
                if (turns.pending.isEmpty() || state.value.partial.isNotEmpty() || state.value.speaking) continue
                val wait = if (' ' in turns.pending) 160 else 850
                if (now - lastInput < wait) continue
                if (turns.flush(manager.main)) state.update { it.copy(queued = "") }
            }
        }
        LocalSpeech(model).listen(
            playback = { playbackRef },
            paused = { state.value.paused },
            onLevel = { volume -> LiveVoice.levels.update { it.drop(1) + volume } },
            interrupt = { reference ->
                withContext(Dispatchers.Main.immediate) {
                    if (stopping || playbackRef !== reference) return@withContext false
                    skip()
                    speaker?.stop()
                    playbackRef = null
                    state.update { it.copy(speaking = false) }
                    true
                }
            },
            ready = {
                launch {
                    state.update { it.copy(ready = true, download = null) }
                    getSystemService(NotificationManager::class.java).notify(ID, notification(listening))
                }
            },
        ) { text, final ->
            withContext(Dispatchers.Main.immediate) {
                if (stopping || state.value.paused || state.value.speaking || !turns.matches(manager.main)) return@withContext
                lastInput = SystemClock.elapsedRealtime()
                if (!final) {
                    state.update { it.copy(partial = text) }
                } else {
                    state.update { it.copy(partial = "") }
                    val command = stripWakeWord(text)
                    if (command.isBlank()) return@withContext
                    when (spokenCommand(command)) {
                        "приостанови микрофон", "пауза микрофона", "pause the microphone", "pause microphone" -> LiveVoice.togglePause()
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
                        "сколько задач", "сколько активных задач", "how many tasks", "how many active tasks" -> {
                            val active = manager.activeStates.value.values.count { it.isRunning }
                            val watches = com.niki914.zafiro.app.watch.WatchService.tasks.values.count {
                                it.owner == agent.conversation.value.id?.value
                            }
                            val count = if (english) "Running tasks: $active. Watches in this chat: $watches."
                                else "Активных задач: $active. Наблюдений в этом чате: $watches."
                            state.update { it.copy(dialogue = count) }
                            launch { play(count) }
                        }
                        "выключи микрофон", "заверши голосовой чат", "останови запись", "отключи микрофон",
                        "turn off the microphone", "turn off microphone", "stop recording", "end voice chat" -> finishSession()
                        "прочитай последний ответ", "повтори ответ", "повторяй ответ", "repeat the answer",
                        "repeat your answer" -> launch { play(turns.answer()) }
                        "останови задачу", "stop the task" -> agent.stop()
                        else -> {
                            val next = deferredCommand(command)
                            if (next == null && agent.status.value.isRunning) {
                                if (questions.trySend(command).isFailure) state.update { it.copy(error = R.string.voice_queue_full) }
                                else state.update { it.copy(dialogue = command) }
                                return@withContext
                            }
                            if (!turns.append(next ?: command)) return@withContext finishSession(R.string.voice_too_long)
                            state.update { it.copy(queued = turns.pending) }
                        }
                    }
                }
            }
        }
    }

    private suspend fun play(raw: String, watchUpdate: Boolean = false) = audioGate.withLock {
        val text = spokenText(raw)
        if (text.isBlank() || stopping) return@withLock
        while (state.value.partial.isNotBlank() && !stopping) delay(100)
        if (stopping || LiveVoice.owner !== manager.main) return@withLock
        val job = scope.launch {
            playbackRef = PlaybackReference(text)
            state.update { it.copy(speaking = true, partial = "", spoken = text) }
            getSystemService(NotificationManager::class.java).notify(ID, notification(R.string.voice_speaking))
            try {
                val played = try {
                    piper?.speak(text) == true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: RuntimeException) {
                    false
                }
                if (!played && speaker?.speak(text) != true) {
                    state.update { it.copy(error = R.string.voice_tts_error) }
                }
                delay(300)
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
