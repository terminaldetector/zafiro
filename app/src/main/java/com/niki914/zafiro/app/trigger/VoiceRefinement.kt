package com.niki914.zafiro.app.trigger

import com.niki914.zafiro.app.parallel.ShiftRequest
import com.niki914.zafiro.app.parallel.TaskRouting
import com.niki914.zafiro.app.parallel.TaskRoute

import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private const val SAMPLE_RATE = 16_000

// The online decoder can keep a single turn for 60 s. Include its last partial frame.
internal class VoiceSegment(limit: Int = SAMPLE_RATE * 61) {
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

/**
 * Keep model input bounded for long dictation. Prefer a quiet 120 ms window near the
 * end of each chunk. No overlap, no duplicate words, no partial result on failure.
 */
internal suspend fun transcribePhrase(audio: FloatArray, infer: (FloatArray) -> String): String {
    val maxChunk = SAMPLE_RATE * 18
    if (audio.size <= maxChunk) return infer(audio).trim()
    var start = 0
    val result = mutableListOf<String>()
    while (start < audio.size) {
        currentCoroutineContext().ensureActive()
        val end = if (audio.size - start <= maxChunk) audio.size else {
            // Reserve enough audio for the final chunk even at 18 s + one sample.
            val last = minOf(start + maxChunk, audio.size - SAMPLE_RATE * 2)
            val radius = SAMPLE_RATE * 60 / 1000
            var best = Double.POSITIVE_INFINITY
            var split = last
            for (center in last downTo (start + SAMPLE_RATE * 12) step (SAMPLE_RATE / 50)) {
                var energy = 0.0
                for (i in center - radius until center + radius) energy += audio[i] * audio[i]
                if (energy < best) {
                    best = energy
                    split = center
                }
            }
            split
        }
        val slice = audio.copyOfRange(start, end)
        val part = try { infer(slice).trim() } finally { slice.fill(0f) }
        if (part.none { it.isLetterOrDigit() }) return ""
        result.add(part)
        start = end
    }
    return result.joinToString(" ")
}

internal class VoiceRefinement(directory: File, threads: Int) : AutoCloseable {
    private val engine = OfflineRecognizer(null, OfflineRecognizerConfig().apply {
        modelConfig.apply {
            numThreads = threads
            tokens = File(directory, "tokens.txt").path
            transducer.encoder = File(directory, "encoder.int8.onnx").path
            transducer.decoder = File(directory, "decoder.onnx").path
            transducer.joiner = File(directory, "joiner.onnx").path
        }
    })

    suspend fun decode(samples: FloatArray) = transcribePhrase(samples, ::infer)

    private fun infer(samples: FloatArray): String {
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

internal val immediateVoiceCommands = setOf(
    "останови задачу", "stop the task",
    "выключи микрофон", "заверши голосовой чат", "останови запись", "отключи микрофон",
    "turn off the microphone", "turn off microphone", "stop recording", "end voice chat",
    "приостанови микрофон", "пауза микрофона", "pause the microphone", "pause microphone",
)

private val localVoiceControls = immediateVoiceCommands + setOf(
    "стоп", "stop", "пауза", "pause", "отмена", "cancel",
    "останови последнюю параллельную задачу", "stop the last parallel task",
    "повтори ответ", "прочитай последний ответ", "repeat the answer", "repeat your answer",
)

private val negation = Regex("""(?<![\p{L}\p{N}])(?:не|ни|нет|никогда|без|not|no|never|don't|don’t|cannot|can't|without)(?![\p{L}\p{N}])""", RegexOption.IGNORE_CASE)
private val quickChecks = setOf(
    "повтори ответ", "прочитай последний ответ", "repeat the answer", "repeat your answer",
    "сколько задач", "сколько активных задач", "how many tasks", "how many active tasks",
    "статус сети агентов", "сколько агентов в сети", "mesh status", "agent network status",
)

// Only a complete, high-confidence local command can skip GigaAM. Never act on a partial,
// combine decoders to infer a media key or bypass a possible negation in the other language.
internal fun needsRefinement(text: String, scores: FloatArray, other: String): Boolean {
    val command = stripWakeWord(text)
    if (spokenCommand(command) in immediateVoiceCommands) return false
    if (negation.containsMatchIn(other) || scores.isEmpty() || !(scores.average() >= -0.95)) return true
    if (ShiftRequest.parse(command) != null) return false
    if (command.contains('?') && spokenCommand(command) !in quickChecks) return true
    return spokenCommand(command) !in quickChecks && TaskRouting.player(command) == null
}

private val parallelStart = Regex(
    """^(?:параллельно|отдельная задача|запусти параллельно|in parallel|separate task|run in parallel)[,:\s—-]+(.+)$""",
    RegexOption.IGNORE_CASE,
)

internal fun parallelCommand(text: String) = parallelStart.matchEntire(text.trim())
    ?.groupValues?.get(1)?.trim()?.takeIf { it.any(Char::isLetterOrDigit) }

internal fun refinedText(first: String, second: String): String {
    if (second.none { it.isLetterOrDigit() } || second.length > 2000) return first
    // Do not turn a short interruption or microphone command into ordinary chat.
    if (spokenCommand(stripWakeWord(first)) in localVoiceControls) return first
    // Never remove a detected negation or turn a question into a parallel task just by punctuation.
    val initialNegations = negation.findAll(first).count()
    val revisedNegations = negation.findAll(second).count()
    if (initialNegations > revisedNegations) return first
    if (initialNegations == revisedNegations && losesMixedSpeech(first, second)) return first
    if (spokenCommand(second) in setOf("да", "yes", "ок", "ok") &&
        spokenCommand(first) != spokenCommand(second)) return first
    if (parallelCommand(first) == null && parallelCommand(second) != null) return first
    if (parallelCommand(first) != null && parallelCommand(second) == null) return first
    val heard = TaskRouting.mediaIntent(stripWakeWord(first))
    val revised = TaskRouting.mediaIntent(stripWakeWord(second))
    // A second pass must never invent a media key, invert its direction or remove a condition.
    if (revised != null && revised != heard) return first
    // A refinement must not drop part of a recognized brief or convert it to another action.
    val brief = ShiftRequest.parse(stripWakeWord(first))
    if (brief != null && initialNegations == revisedNegations) return first
    if (TaskRouting.route(second, true) is TaskRoute.Parallel && TaskRouting.route(first, true) !is TaskRoute.Parallel) {
        return first
    }
    return second
}
