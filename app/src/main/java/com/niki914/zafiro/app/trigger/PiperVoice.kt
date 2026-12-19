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
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

internal class PiperVoice(private val context: Context, private val directory: File) {
    suspend fun speak(text: String): Boolean = withContext(Dispatchers.Default) {
        val cfg = OfflineTtsConfig().apply {
            model.numThreads = 2
            model.vits.model = File(directory, "ru_RU-denis-medium.onnx").path
            model.vits.tokens = File(directory, "tokens.txt").path
            model.vits.dataDir = File(directory, "espeak-ng-data").path
        }
        val engine = OfflineTts(null, cfg)
        val focus = SpeechFocus(context)
        try {
            var played = false
            flow {
                for (segment in speechSegments(text)) {
                    currentCoroutineContext().ensureActive()
                    val audio = engine.generate(segment, 0, 1.04f)
                    if (audio.samples.isNotEmpty()) emit(audio)
                }
            }.buffer(1).collect { audio ->
                currentCoroutineContext().ensureActive()
                val track = AudioTrack.Builder().setTransferMode(AudioTrack.MODE_STATIC)
                    .setAudioAttributes(speechAttributes)
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(audio.sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).build())
                    .setBufferSizeInBytes(audio.samples.size * 4).build()
                try {
                    val count = track.write(audio.samples, 0, audio.samples.size, AudioTrack.WRITE_BLOCKING)
                    check(count == audio.samples.size)
                    focus.start()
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
            try { focus.close() } finally { engine.release() }
        }
    }
}
