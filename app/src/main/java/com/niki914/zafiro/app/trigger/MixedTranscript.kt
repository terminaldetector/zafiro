package com.niki914.zafiro.app.trigger

import com.k2fsa.sherpa.onnx.OnlineRecognizerResult
import com.niki914.zafiro.app.parallel.TaskRouting

private val englishNames = Regex(
    """(?<![\p{L}\d_])(?:youtube(?: music)?|google (?:maps|play|chrome|drive)|git ?hub(?: actions)?|""" +
        """chat *g *p *t|open *a *i|spotify|telegram|whatsapp|bluetooth|wi[ -]?fi|chrome|firefox|android auto|""" +
        """a *p *i|m *c *p|qwen|discord|netflix|gmail|yandex music)(?![\p{L}\d_])""", RegexOption.IGNORE_CASE,
)
private val russianNamesInEnglish = Regex(
    """(?<![\p{L}\d_])(?:вкус[ -]?вилл?|яндекс (?:музык[ау]|карт[ыа]|навигатор)|телеграмм?)(?![\p{L}\d_])""",
    RegexOption.IGNORE_CASE,
)
private val russianFrame = Regex("""(?<![\p{L}\d_])(?:открой|запусти|проверь|найди|покажи|включи|выключи|через|приложение|плейлист|статус|музыку|сообщения|маршрут)(?![\p{L}\d_])""", RegexOption.IGNORE_CASE)
private val englishFrame = Regex("""(?<![\p{L}\d_])(?:open|launch|check|find|show|play|start|search|navigate|route|playlist|messages)(?![\p{L}\d_])""", RegexOption.IGNORE_CASE)
private val keepWord = Regex("""(?<![\p{L}\d_])(?:не|нет|ни|без|никогда|отмена|стоп|stop|no|not|never|don't|don’t|without|если|if|and|и|или|or|когда|when)(?![\p{L}\d_])""", RegexOption.IGNORE_CASE)
private val word = Regex("""[\p{L}\d'-]+""")

private data class TimedWord(val range: IntRange, val start: Float, val end: Float, val confidence: Double)

// Both decoders see the same PCM. Map tokens only if their concatenation matches the transcript.
private fun timedWords(result: OnlineRecognizerResult): List<TimedWord>? {
    val tokens = result.tokens
    val times = result.timestamps
    val scores = result.ysProbs
    if (tokens.isEmpty() || tokens.size != times.size || times.size != scores.size ||
        times.indices.any { times[it] < 0f || !times[it].isFinite() || !scores[it].isFinite() || (it > 0 && times[it] < times[it - 1]) }
    ) return null
    val raw = tokens.joinToString("")
    val text = result.text.trim()
    if (raw.trim() != text || text.isEmpty()) return null
    val leading = raw.length - raw.trimStart().length
    val owner = IntArray(raw.length)
    var offset = 0
    tokens.forEachIndexed { index, token ->
        owner.fill(index, offset, offset + token.length)
        offset += token.length
    }
    return word.findAll(text).map { match ->
        val from = owner[leading + match.range.first]
        val to = owner[leading + match.range.last]
        TimedWord(match.range, times[from], times[to], (from..to).map { scores[it] }.average())
    }.toList()
}

// Both recognizers reuse the same hypothesis across many 60 ms frames. Only realign
// when words change, then always rescore the final with the latest token timings.
internal class StreamingTranscript {
    private var russian = ""
    private var english = ""
    private var winner = ""
    private var caption = ""

    fun reset() {
        russian = ""
        english = ""
        winner = ""
        caption = ""
    }

    fun resolve(ru: OnlineRecognizerResult, en: OnlineRecognizerResult, selected: String, final: Boolean): String {
        if (!final && russian == ru.text && english == en.text && winner == selected) return caption
        russian = ru.text
        english = en.text
        winner = selected
        caption = mixedTranscript(ru, en, selected)
        return caption
    }
}

internal fun mixedTranscript(ru: OnlineRecognizerResult, en: OnlineRecognizerResult, selected: String): String {
    val russian = ru.text.trim()
    val english = en.text.trim()
    if (russian.isEmpty() || english.isEmpty() || preserveWording(russian) || preserveWording(english) ||
        '?' in english || '?' in russian) return selected
    val named = mergeNames(ru, en, selected)
    if (named != selected) return named

    // A title, search query or sentence can switch languages without a known app name.
    // Require consecutive strong English words and a distinct Russian context on the
    // same clock. A short ambiguous word on its own is not evidence of a switch.
    val source = timedWords(en) ?: return selected
    val base = timedWords(ru) ?: return selected
    if (source.size < 2 || base.size < 2) return selected
    var i = 0
    while (i < source.size) {
        val begin = i
        while (i < source.size && source[i].confidence >= -0.82) i++
        val span = source.subList(begin, i)
        val next = source.getOrNull(i)
        i++
        if (span.size < 2 || span.last().end - span.first().start < 0.32f) continue
        val score = span.map { it.confidence }.average()
        if (score < -0.53) continue
        val start = span.first().start - 0.25f
        val end = span.last().end + 0.015f
        val left = base.indexOfFirst { it.end >= start }.let { if (it < 0) base.size else it }
        val right = base.indexOfLast { it.start <= end } + 1
        val before = base.take(left)
        val after = base.drop(right)
        val context = before + after
        if (context.size < 2 || context.map { it.confidence }.average() < -1.05) continue
        // Never drop a remaining clause from the English transcript or attach
        // unconfirmed syllables from the other decoder to a monolingual command.
        if (before.isEmpty() && begin > 0 || after.isEmpty() && next != null) continue
        if (before.isNotEmpty() && before.last().end > start - 0.02f) continue
        val overlap = base.subList(left, right)
        if (overlap.isNotEmpty() && score - overlap.map { it.confidence }.average() < 0.26) continue
        val replaced = overlap.joinToString(" ") { russian.substring(it.range) }
        if (keepWord.containsMatchIn(replaced) || replaced.any(Char::isDigit) || russianFrame.containsMatchIn(replaced)) continue
        val phrase = english.substring(span.first().range.first, span.last().range.last + 1)
        if (phrase.any(Char::isDigit) || phrase.count(Char::isLetter) < 7) continue
        if (selected == english) {
            val outside = english.take(span.first().range.first) + " " + english.drop(span.last().range.last + 1)
            if (keepWord.containsMatchIn(outside) || outside.any(Char::isDigit)) continue
        }
        val prefix = before.lastOrNull()?.let { russian.take(it.range.last + 1) }.orEmpty()
        val suffix = after.firstOrNull()?.let { russian.drop(it.range.first) }.orEmpty()
        val merged = listOf(prefix, phrase, suffix).filter(String::isNotBlank).joinToString(" ")
        // A splice must not introduce a local player action that neither decoder heard.
        val key = TaskRouting.mediaIntent(merged)
        if (key == null || key == TaskRouting.mediaIntent(selected)) return merged
    }
    return selected
}

private fun mergeNames(ru: OnlineRecognizerResult, en: OnlineRecognizerResult, selected: String): String {
    val russian = ru.text.trim()
    val english = en.text.trim()
    val useRussian = russianFrame.containsMatchIn(russianNamesInEnglish.replace(russian, " "))
    val useEnglish = englishFrame.containsMatchIn(englishNames.replace(english, " "))
    if (useRussian == useEnglish) return selected
    val base = if (useRussian) russian else english
    val donor = if (useRussian) english else russian
    val names = if (useRussian) englishNames else russianNamesInEnglish
    if (!names.containsMatchIn(donor) ||
        (selected != base && keepWord.containsMatchIn(selected))) return selected
    val source = timedWords(if (useRussian) en else ru) ?: return selected
    val destination = timedWords(if (useRussian) ru else en) ?: return selected
    var result = base
    var limit = base.length + 1
    for (match in names.findAll(donor).toList().asReversed()) {
        val span = source.filter { it.range.last >= match.range.first && it.range.first <= match.range.last }
        if (span.isEmpty() || span.any { it.confidence < -1.05 }) continue
        // The English decoder places initial tokens slightly later than the Russian one.
        val start = span.first().start - if (useRussian) 0.20f else 0.08f
        val end = span.last().end + if (useRussian) 0.015f else 0.12f
        val covered = destination.filter {
            it.start <= end && it.end >= start &&
                // A conjunction just after an English name belongs to the rest of the request.
                !(it.start > span.last().end && keepWord.matches(base.substring(it.range)))
        }
        val left = covered.firstOrNull()?.range?.first
            ?: destination.firstOrNull { it.start > end }?.range?.first ?: base.length
        val right = covered.lastOrNull()?.range?.last?.plus(1) ?: left
        if (left == 0 || right >= limit || covered.size > 5) continue
        val old = base.substring(left, right)
        if (keepWord.containsMatchIn(old) || old.any(Char::isDigit) ||
            russianFrame.containsMatchIn(old) || englishFrame.containsMatchIn(old)) continue
        val target = cleanTranscript(match.value, false)
        val before = result.take(left).trimEnd()
        val after = result.drop(right).trimStart()
        result = listOf(before, target, after).filter(String::isNotBlank).joinToString(" ")
        limit = left
    }
    return if (limit > base.length) selected else result
}

internal fun losesMixedSpeech(first: String, second: String): Boolean {
    if (first.none { it in 'А'..'я' } || first.none { it in 'A'..'Z' || it in 'a'..'z' }) return false
    val revised = cleanTranscript(second, false)
    // A monolingual refinement can omit an entire foreign-language clause.
    if (revised.none { it in 'А'..'я' || it == 'ё' || it == 'Ё' } ||
        revised.none { it in 'A'..'Z' || it in 'a'..'z' }) return true
    return sequenceOf(englishNames, russianNamesInEnglish).any { names ->
        names.findAll(first).any { !revised.contains(cleanTranscript(it.value, false), ignoreCase = true) }
    }
}
