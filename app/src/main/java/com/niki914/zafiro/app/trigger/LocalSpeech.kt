package com.niki914.zafiro.app.trigger

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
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
            endpointConfig.rule2.minTrailingSilence = 0.60f
            endpointConfig.rule3.minUtteranceLength = 60f
        }
        return OnlineRecognizer(null, cfg)
    }

    private inner class Decoder(val engine: OnlineRecognizer) : AutoCloseable {
        val stream = if (english) engine.createStream() else engine.createStream(
            "выключи микрофон/заверши голосовой чат/повтори ответ/останови запись/прочитай последний ответ/" +
                "зефир/напомни/покажи/проверь/блютуз/вкусвилл/телеграм/браузер/голосовой ввод/список задач/" +
                "музыку/следующий трек/предыдущий трек/на паузу/статус заказа/заказ готов/курьера/маршрут/не включай/не переключай/" +
                "открой/запусти/ютуб/ютуб мьюзик/гугл карты/спотифай/гитхаб/чат джи пи ти"
        )

        init { check(stream.ptr != 0L) }

        fun feed(samples: FloatArray) {
            stream.acceptWaveform(samples, rate)
        }

        fun ready() = engine.isReady(stream)
        fun decode() { while (ready()) engine.decode(stream) }
        fun result() = engine.getResult(stream)
        fun end() = engine.isEndpoint(stream)
        fun reset() = engine.reset(stream)
        override fun close() {
            try { stream.release() } finally { engine.release() }
        }
    }

    private fun decoder(): Decoder {
        val engine = recognizer()
        try {
            return Decoder(engine)
        } catch (error: Throwable) {
            engine.release()
            throw error
        }
    }

    // Permission is checked by the visible activity and again by the microphone service.
    @SuppressLint("MissingPermission")
    suspend fun listen(
        route: HeadsetRoute,
        playback: () -> PlaybackReference?,
        paused: () -> Boolean,
        onLevel: (Float) -> Unit,
        interrupt: suspend (PlaybackReference) -> Boolean,
        alternateModel: File?,
        ready: (Boolean) -> Unit,
        refine: Boolean,
        result: suspend (String, Boolean, FloatArray?) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val primary = decoder()
        try {
            ensureActive()
            val other = alternateModel?.let {
                try { LocalSpeech(it).decoder() } catch (_: Exception) { null }
            }
            try {
                val language = VoiceLanguage()
                val mixed = StreamingTranscript()
                val endpoint = VoiceEndpoint(rate)
                fun reset() {
                    primary.reset()
                    other?.reset()
                    language.reset()
                    mixed.reset()
                    endpoint.reset()
                }
                ensureActive()
                val channel = AudioFormat.CHANNEL_IN_MONO
                val pcm = AudioFormat.ENCODING_PCM_16BIT
                val minSize = AudioRecord.getMinBufferSize(rate, channel, pcm)
                check(minSize > 0)
                val mic = AudioRecord(route.source, rate, channel, pcm, maxOf(minSize, rate))
                val segment = if (refine) VoiceSegment() else null
                var echo: AcousticEchoCanceler? = null
                var noise: NoiseSuppressor? = null
                try {
                    check(mic.state == AudioRecord.STATE_INITIALIZED)
                    echo = runCatching {
                        if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(mic.audioSessionId) else null
                    }.getOrNull()
                    noise = runCatching {
                        if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(mic.audioSessionId) else null
                    }.getOrNull()
                    runCatching { noise?.setEnabled(true) }
                    val echoEnabled = runCatching { echo?.setEnabled(true); echo?.enabled == true }.getOrDefault(false)
                    route.prepare(mic)
                    mic.startRecording()
                    check(mic.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                    route.verify(mic)
                    val barge = BargeIn(echoEnabled, headset = route.selected)
                    ready(other != null)
                    val samples = ShortArray(960)
                    val buffer = FloatArray(samples.size)
                    var last = ""
                    var output: PlaybackReference? = null
                    var interrupted = false
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        if (paused()) {
                            mic.stop()
                            segment?.clear()
                            reset()
                            last = ""
                            output = null
                            interrupted = false
                            barge.reset()
                            while (paused()) kotlinx.coroutines.delay(80L)
                            route.prepare(mic)
                            mic.startRecording()
                            check(mic.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                            route.verify(mic)
                        }
                        val n = mic.read(samples, 0, samples.size)
                        route.checkInput(mic)
                        check(n > 0)
                        val current = playback()
                        if (output !== current) {
                            segment?.clear()
                            if (!interrupted || current != null) {
                                reset()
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
                        val rms = kotlin.math.sqrt(power / n)
                        onLevel((rms * 14f).coerceIn(0f, 1f))
                        val frame = if (n == buffer.size) buffer else buffer.copyOf(n)
                        if (current == null && !interrupted) segment?.append(frame)
                        primary.feed(frame)
                        other?.feed(frame)
                        // Most 60 ms frames do not need an inference step. Fan out only when both do.
                        if (other != null && other.ready() && primary.ready()) {
                            coroutineScope {
                                val secondary = async(Dispatchers.Default) { other.decode() }
                                primary.decode()
                                secondary.await()
                            }
                        } else {
                            primary.decode()
                            other?.decode()
                        }
                        val first = primary.result()
                        val second = other?.result()
                        val primaryEnd = primary.end()
                        val secondaryEnd = other?.end() == true
                        val firstText = speechWords(first.text)
                        val secondText = speechWords(second?.text.orEmpty())
                        // One shared endpoint and one final result, even if one language decoded silence.
                        val candidate = phraseEnd(firstText, primaryEnd, secondText, secondaryEnd)
                        val selected = if (second != null && language.chooseAlternate(
                                firstText, first.ysProbs, secondText, second.ysProbs, candidate, current,
                            )) secondText else firstText
                        val end = endpoint.accept(selected, candidate, rms, n)
                        // Partial captions and the single final use the same timeline. Echo detection
                        // must see the untouched decoder output until the speaker falls silent.
                        val text = if (current == null && !interrupted && second != null) {
                            mixed.resolve(first, second, selected, end)
                        } else selected
                        val pcm = if (end && segment != null && text.isNotBlank() && !interrupted) {
                            val refineFinal = when (text) {
                                firstText -> needsRefinement(text, first.ysProbs, secondText)
                                secondText -> second == null || needsRefinement(text, second.ysProbs, firstText)
                                else -> true
                            }
                            if (refineFinal) segment.take() else null
                        } else null
                        if (end) {
                            segment?.clear()
                            reset()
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
                    segment?.clear()
                    runCatching { noise?.release() }
                    runCatching { echo?.release() }
                    mic.release()
                }
            } finally {
                other?.close()
            }
        } finally {
            primary.close()
        }
    }
}
