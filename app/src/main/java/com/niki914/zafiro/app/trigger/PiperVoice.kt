package com.niki914.zafiro.app.trigger

import android.content.Context
import android.media.AudioFormat
import android.media.AudioTrack
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

internal class PiperVoice(private val context: Context, private val directory: File, private val route: HeadsetRoute? = null) : AutoCloseable {
    private val gate = Mutex()
    private var engine: OfflineTts? = null

    private fun createEngine(): OfflineTts {
        val cfg = OfflineTtsConfig().apply {
            model.numThreads = 2
            model.vits.model = File(directory, "ru_RU-denis-medium.onnx").path
            model.vits.tokens = File(directory, "tokens.txt").path
            model.vits.dataDir = File(directory, "espeak-ng-data").path
        }
        return OfflineTts(null, cfg)
    }

    // One model per voice session, including after an interruption. Only one native
    // synthesis at a time, even while a cancelled producer is winding down.
    suspend fun speak(text: String): Boolean = withContext(Dispatchers.Default) {
        gate.withLock {
            val tts = engine ?: createEngine().also { engine = it }
            play(tts, text)
        }
    }

    override fun close() {
        engine?.release()
        engine = null
    }

    private suspend fun play(tts: OfflineTts, text: String): Boolean {
        val gain = VoiceGain(VoiceOutput.read(context).gainDb)
        val focus = SpeechFocus(context)
        return try {
            var played = false
            flow {
                for (segment in speechSegments(text)) {
                    currentCoroutineContext().ensureActive()
                    val audio = tts.generate(segment, 0, 1.04f)
                    if (audio.samples.isNotEmpty()) emit(audio)
                }
            }.buffer(1).collect { audio ->
                currentCoroutineContext().ensureActive()
                val track = AudioTrack.Builder().setTransferMode(AudioTrack.MODE_STATIC)
                    .setAudioAttributes(route?.attributes ?: speechAttributes)
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(audio.sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).build())
                    .setBufferSizeInBytes(audio.samples.size * 4).build()
                try {
                    gain.amplify(audio.samples)
                    val count = track.write(audio.samples, 0, audio.samples.size, AudioTrack.WRITE_BLOCKING)
                    check(count == audio.samples.size)
                    focus.start()
                    route?.checkOutput(track)
                    track.play()
                    played = true
                    withTimeoutOrNull(count * 1000L / audio.sampleRate + 1500) {
                        while (track.playbackHeadPosition < count) delay(40)
                    }
                } finally {
                    track.release()
                }
            }
            played
        } finally {
            focus.close()
        }
    }
}
