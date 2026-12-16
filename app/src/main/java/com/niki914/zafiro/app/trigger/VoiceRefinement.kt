package com.niki914.zafiro.app.trigger

import com.niki914.zafiro.app.parallel.TaskRouting
import com.niki914.zafiro.app.parallel.TaskRoute

import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import java.io.File

// Raw PCM never leaves memory. Do not transcribe only the tail of a long sentence.
internal class VoiceSegment(limit: Int = 16_000 * 18) {
    private val buffer = FloatArray(limit)
    private var size = 0
    private var overflow = false

    fun append(samples: FloatArray) {
        if (overflow || samples.size > buffer.size - size) {
            overflow = true
            return
        }
        samples.copyInto(buffer, size)
        size += samples.size
    }

    fun take(): FloatArray? {
        val copy = if (overflow || size == 0) null else buffer.copyOf(size)
        clear()
        return copy
    }

    fun clear() {
        buffer.fill(0f, 0, size)
        size = 0
        overflow = false
    }
}

internal class VoiceRefinement(directory: File) : AutoCloseable {
    private val engine = OfflineRecognizer(null, OfflineRecognizerConfig().apply {
        modelConfig.apply {
            numThreads = 2
            tokens = File(directory, "tokens.txt").path
            transducer.encoder = File(directory, "encoder.int8.onnx").path
            transducer.decoder = File(directory, "decoder.onnx").path
            transducer.joiner = File(directory, "joiner.onnx").path
        }
    })

    fun decode(samples: FloatArray): String {
        val stream = engine.createStream()
        return try {
            stream.acceptWaveform(samples, 16000)
            engine.decode(stream)
            engine.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }

    override fun close() = engine.release()
}

private val negation = Regex("""(?<![\p{L}\p{N}])(?:не|ни|нет|никогда|без|not|no|never|don't|don’t|cannot|can't|without)(?![\p{L}\p{N}])""", RegexOption.IGNORE_CASE)
private val parallelStart = Regex(
    """^(?:параллельно|отдельная задача|запусти параллельно|in parallel|separate task|run in parallel)[,:\s—-]+(.+)$""",
    RegexOption.IGNORE_CASE,
)

internal fun parallelCommand(text: String) = parallelStart.matchEntire(text.trim())
    ?.groupValues?.get(1)?.trim()?.takeIf { it.any(Char::isLetterOrDigit) }

internal fun refinedText(first: String, second: String): String {
    if (second.isBlank() || second.length > 2000) return first
    // Never remove a detected negation or turn a question into a parallel task just by punctuation.
    if (negation.containsMatchIn(first) && !negation.containsMatchIn(second)) return first
    if (parallelCommand(first) == null && parallelCommand(second) != null) return first
    if (parallelCommand(first) != null && parallelCommand(second) == null) return first
    if (TaskRouting.route(second, true) is TaskRoute.Parallel && TaskRouting.route(first, true) !is TaskRoute.Parallel) {
        return first
    }
    if ((TaskRouting.pauseMusic(second) || TaskRouting.containsPausePair(second)) &&
        !TaskRouting.pauseMusic(first) && !TaskRouting.containsPausePair(first)) return first
    return second
}
