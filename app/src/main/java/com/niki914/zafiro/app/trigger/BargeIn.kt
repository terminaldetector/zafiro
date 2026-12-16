package com.niki914.zafiro.app.trigger

import com.niki914.zafiro.app.parallel.TaskRouting

/** A playback reference only lives for the current utterance. No audio samples are stored. */
internal class PlaybackReference(text: String) {
    private class Transcript(text: String) {
        val tokens = wordsOf(text)
        val words = tokens.toHashSet()
        val stems = words.filter { it.length >= 4 }.map { it.take(4) }.toHashSet()
        val line = tokens.joinToString(" ")
    }

    // Maintain identity for the microphone while the remote transcript grows.
    @Volatile private var transcript = Transcript(text)
    fun update(text: String) { transcript = Transcript(text) }
    val words get() = transcript.words
    private val stems get() = transcript.stems

    // Streaming hypotheses often truncate the last word or change a Russian inflection.
    fun resembles(word: String) = word in words || (word.length >= 4 && word.take(4) in stems)
    val line get() = transcript.line
    fun matchesSpeech(text: String): Boolean {
        val phrase = wordsOf(text).joinToString(" ")
        return phrase.isNotEmpty() && line.contains(phrase)
    }
}

private val tokens = Regex("[\\p{L}\\p{N}]+")
private fun wordsOf(text: String) = tokens.findAll(text.lowercase().replace('ё', 'е')).map { it.value }.toList()

internal class BargeIn(private val echoCancellation: Boolean) {
    private val cues = setOf("зефир", "zephyr", "стоп", "stop", "погоди", "подожди", "пауза", "wait", "pause")
    private var echoWords = 0
    private var candidate = ""
    private var hits = 0

    fun reset() {
        candidate = ""
        hits = 0
    }

    // Some vendors do not expose an acoustic echo canceller. Require more stable frames there.
    // Partial ASR can contain the end of the spoken answer followed by the user's interruption.
    fun accepts(reference: PlaybackReference, hypothesis: String, final: Boolean): Boolean {
        val all = wordsOf(hypothesis)
        if (all.isEmpty() || reference.line.contains(all.joinToString(" "))) {
            reset()
            return false
        }
        var prefix = 0
        while (prefix < all.size && all[prefix] in reference.words) prefix++
        val skip = if (prefix >= 2 && reference.line.contains(all.take(prefix).joinToString(" "))) prefix else 0
        val words = all.drop(skip)
        val first = words.firstOrNull().orEmpty()
        val cue = first in cues && !reference.resembles(first)
        val distinct = words.filter { it.length >= 2 && !reference.resembles(it) }.distinct()
        val short = first in shortReplies && !reference.resembles(first)
        val novel = distinct.size >= 2 && distinct.size * 2 >= words.size &&
            words.take(2).any { it in distinct } && distinct.any { it.length >= 3 }
        if (!cue && !novel && !short) {
            reset()
            return false
        }
        val key = if (cue || short) first else distinct.take(2).joinToString(" ")
        if (candidate == key) hits++ else {
            candidate = key
            hits = 1
        }
        val accepted = final || hits >= if (cue || echoCancellation) 2 else 4
        if (accepted) echoWords = skip
        return accepted
    }

    private val shortReplies = setOf("нет", "хватит", "постой", "отмена", "тише",
        "слушай", "no", "cancel", "enough", "sorry", "actually", "hold", "why", "почему")

    fun command(text: String): String {
        val first = tokens.findAll(text).drop(echoWords).firstOrNull() ?: return ""
        val phrase = text.substring(first.range.first)
        // "Stop music" is a command even during TTS. "Stop" alone just interrupts it.
        if (TaskRouting.pauseMusic(phrase) || TaskRouting.containsPausePair(phrase)) return phrase
        if (phrase.lowercase().trimEnd('.', '!', '?') in setOf(
                "stop the task", "stop recording", "stop the last parallel task", "pause microphone", "pause the microphone",
            )) return phrase
        return if (first.value.lowercase() in cues) text.substring(first.range.last + 1)
            .trimStart(' ', '.', ',', '!', '?', '—') else text.substring(first.range.first)
    }
}

internal fun stripWakeWord(text: String): String {
    val first = tokens.find(text) ?: return ""
    if (text.startsWith("Zephyr Mesh", true) || text.startsWith("зефир меш", true) ||
        text.startsWith("зефир мэш", true)) return text
    return when (first.value.lowercase()) {
        "зефир", "zephyr" -> text.substring(first.range.last + 1).trimStart(' ', '.', ',', '!', '?', '—')
        else -> text
    }
}
