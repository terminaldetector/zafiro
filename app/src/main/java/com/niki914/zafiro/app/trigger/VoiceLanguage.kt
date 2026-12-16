package com.niki914.zafiro.app.trigger

/** Scores are mean token log probabilities, not calibrated language probabilities.
 * Keep the selected language on close partials. Re-evaluate the full phrase at its endpoint.
 */
internal class VoiceLanguage {
    private var alternate = false

    fun reset() { alternate = false }

    fun chooseAlternate(
        primary: String, primaryScores: FloatArray, other: String, otherScores: FloatArray,
        final: Boolean, playback: PlaybackReference?,
    ): Boolean {
        val primaryScore = score(primaryScores)
        val otherScore = score(otherScores)
        // A transcription of our own speech in either language must never trigger barge-in
        // just because the other recognizer made unrelated words out of that same sound.
        val margin = if (final) 0.08 else if (alternate) -0.12 else 0.18
        alternate = when {
            other.isBlank() -> false
            primary.isBlank() -> true
            playback != null && playback.matchesSpeech(primary) -> false
            playback != null && playback.matchesSpeech(other) -> true
            primaryScore == null || otherScore == null -> false
            else -> otherScore - primaryScore > margin
        }
        return alternate
    }

    private fun score(scores: FloatArray): Double? =
        if (scores.isEmpty()) null else scores.average().takeIf { it.isFinite() }
}

// When only one recognizer decoded text, the idle recognizer must neither cut off
// the speaker nor keep the task waiting for its own much longer silence rule.
internal fun phraseEnd(primary: String, primaryEnd: Boolean, other: String, otherEnd: Boolean): Boolean =
    when {
        other.isEmpty() -> primaryEnd
        primary.isEmpty() -> otherEnd
        else -> primaryEnd && otherEnd
    }

// Kroko can emit a period on the trailing silence after the other decoder has finished.
internal fun speechWords(raw: String): String =
    if (raw.any(Char::isLetterOrDigit)) raw.trim() else ""
