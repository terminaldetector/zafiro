package com.niki914.zafiro.app.trigger

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File

internal class LocalSpeech(private val model: File) {
    private val rate = 16000
    private val english = model.name.startsWith(VoiceModels.Pack.English.folder)

    private fun recognizer(): OnlineRecognizer {
        val cfg = OnlineRecognizerConfig().apply {
            featConfig.sampleRate = rate
            featConfig.featureDim = 80
            modelConfig.apply {
                transducer.encoder = File(model, if (english) "encoder.onnx" else "encoder.int8.onnx").path
                transducer.decoder = File(model, "decoder.onnx").path
                transducer.joiner = File(model, if (english) "joiner.onnx" else "joiner.int8.onnx").path
                tokens = File(model, "tokens.txt").path
                // Only the Russian model ships a vocabulary for contextual bias.
                if (!english) {
                    modelingUnit = "bpe"
                    bpeVocab = File(model, "bpe.vocab").path
                }
                numThreads = 2
                debug = false
            }
            decodingMethod = if (english) "greedy_search" else "modified_beam_search"
            maxActivePaths = 6
            hotwordsScore = 1.5f
            enableEndpoint = true
            endpointConfig.rule2.minTrailingSilence = 0.95f
            endpointConfig.rule3.minUtteranceLength = 60f
        }
        return OnlineRecognizer(null, cfg)
    }

    // Permission is checked by the visible activity and again by the microphone service.
    @SuppressLint("MissingPermission")
    suspend fun listen(
        playback: () -> PlaybackReference?,
        paused: () -> Boolean,
        onLevel: (Float) -> Unit,
        interrupt: suspend (PlaybackReference) -> Boolean,
        ready: () -> Unit,
        refine: Boolean,
        result: suspend (String, Boolean, FloatArray?) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val engine = recognizer()
        try {
            ensureActive()
            val stream = if (english) engine.createStream() else engine.createStream(
                "выключи микрофон/заверши голосовой чат/повтори ответ/останови запись/прочитай последний ответ"
            )
            try {
                check(stream.ptr != 0L)
                val channel = AudioFormat.CHANNEL_IN_MONO
                val pcm = AudioFormat.ENCODING_PCM_16BIT
                val minSize = AudioRecord.getMinBufferSize(rate, channel, pcm)
                check(minSize > 0)
                val mic = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, channel, pcm, maxOf(minSize, rate))
                var echo: AcousticEchoCanceler? = null
                try {
                    check(mic.state == AudioRecord.STATE_INITIALIZED)
                    echo = runCatching {
                        if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(mic.audioSessionId) else null
                    }.getOrNull()
                    val barge = BargeIn(runCatching { echo?.setEnabled(true); echo?.enabled == true }.getOrDefault(false))
                    mic.startRecording()
                    check(mic.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                    ready()
                    val samples = ShortArray(960)
                    val buffer = FloatArray(samples.size)
                    val segment = if (refine) VoiceSegment() else null
                    var last = ""
                    var output: PlaybackReference? = null
                    var interrupted = false
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        if (paused()) {
                            mic.stop()
                            segment?.clear()
                            engine.reset(stream)
                            last = ""
                            output = null
                            interrupted = false
                            barge.reset()
                            while (paused()) kotlinx.coroutines.delay(80L)
                            mic.startRecording()
                            check(mic.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                        }
                        val n = mic.read(samples, 0, samples.size)
                        check(n > 0)
                        val current = playback()
                        if (output !== current) {
                            segment?.clear()
                            if (!interrupted || current != null) {
                                engine.reset(stream)
                                last = ""
                                interrupted = false
                            }
                            output = current
                            barge.reset()
                        }
                        var power = 0f
                        for (i in 0 until n) {
                            buffer[i] = samples[i] / 32768f
                            power += buffer[i] * buffer[i]
                        }
                        onLevel((kotlin.math.sqrt(power / n) * 14f).coerceIn(0f, 1f))
                        val frame = if (n == buffer.size) buffer else buffer.copyOf(n)
                        if (current == null && !interrupted) segment?.append(frame)
                        stream.acceptWaveform(frame, rate)
                        while (engine.isReady(stream)) engine.decode(stream)
                        val text = engine.getResult(stream).text.trim()
                        val end = engine.isEndpoint(stream)
                        val pcm = if (end && text.isNotBlank() && !interrupted) segment?.take() else null
                        if (end) {
                            segment?.clear()
                            engine.reset(stream)
                        }
                        if (current != null && !interrupted) {
                            if (barge.accepts(current, text, end)) interrupted = interrupt(current)
                            if (end) barge.reset()
                            if (!interrupted) continue
                        }
                        if (playback() != null && !interrupted) continue
                        val accepted = if (interrupted) barge.command(text) else text
                        if (accepted != last || (end && accepted.isNotBlank())) result(accepted, end, pcm)
                        if (end) interrupted = false
                        last = if (end) "" else accepted
                    }
                } finally {
                    echo?.release()
                    mic.release()
                }
            } finally {
                stream.release()
            }
        } finally {
            engine.release()
        }
    }
}
