package com.niki914.zafiro.app.trigger

import android.content.Context
import android.os.PowerManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Each poll returns immediately. Only output is serialized, with the latest pending update per task. */
internal class TaskSpeech(
    private val context: Context,
    private val scope: CoroutineScope,
    private val finished: () -> Unit,
) {
    private val jobs = linkedMapOf<String, Job>()
    private val output = kotlinx.coroutines.sync.Mutex()
    val busy get() = jobs.isNotEmpty()

    fun cancel(id: String) { jobs[id]?.cancel() }
    fun cancelAll() { jobs.values.toList().forEach { it.cancel() } }

    fun enqueue(id: String, owner: String, text: String) {
        cancel(id)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                output.lock()
                try {
                    withTimeoutOrNull(90000L) { play(owner, spokenText(text)) }
                } finally {
                    output.unlock()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // A private notification is always posted before attempting speech.
            } catch (_: LinkageError) {
                // No native speech engine on this device.
            } finally {
                jobs.remove(id, checkNotNull(coroutineContext[Job]))
                finished()
            }
        }
        jobs[id] = job
        job.start()
    }

    private suspend fun play(owner: String, text: String) {
        if (LiveVoice.state.value.active) {
            LiveVoice.state.first { it.ready || !it.active }
            if (LiveVoice.owner?.conversation?.value?.id?.value == owner) {
                LiveVoice.announce?.invoke(text)
            }
            return
        }
        val lock = context.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Zephyr:readout")
        lock.acquire(95000)
        try {
            val route = if (VoiceOutput.read(context).headsetOnly) HeadsetRoute(context) else null
            route.use {
                coroutineScope {
                    val reading = launch {
                        val job = coroutineContext.job
                        route?.open(required = true) { job.cancel() }
                        speak(text, route)
                    }
                    val guard = launch {
                        LiveVoice.state.first { it.active }
                        reading.cancel()
                    }
                    try { reading.join() } finally { guard.cancel() }
                }
            }
        } finally {
            if (lock.isHeld) lock.release()
        }
    }

    private suspend fun speak(text: String, route: HeadsetRoute?) {
        val english = context.getSharedPreferences("zephyr_voice", 0).getBoolean("english", false)
        if (!english) {
            try {
                val pack = VoiceModels(context).prepare(VoiceModels.Pack.Voice) {}
                if (PiperVoice(context, pack, route).use { it.speak(text) }) return
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Fall through to Android's installed offline voice.
            }
        }
        val speaker = VoiceReplies(context, english, route)
        try { speaker.speak(text) } finally { speaker.close() }
    }
}
