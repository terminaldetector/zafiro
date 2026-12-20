package com.niki914.zafiro.app.trigger

import com.k2fsa.sherpa.onnx.OnlineRecognizerResult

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
        times.indices.any { !times[it].isFinite() || !scores[it].isFinite() || (it > 0 && times[it] < times[it - 1]) }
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

internal fun mixedTranscript(ru: OnlineRecognizerResult, en: OnlineRecognizerResult, selected: String): String {
    val russian = ru.text.trim()
    val english = en.text.trim()
    if (russian.isEmpty() || english.isEmpty() || preserveWording(selected)) return selected
    val useRussian = russianFrame.containsMatchIn(russianNamesInEnglish.replace(russian, " "))
    val useEnglish = englishFrame.containsMatchIn(englishNames.replace(english, " "))
    if (useRussian == useEnglish) return selected
    val base = if (useRussian) russian else english
    val donor = if (useRussian) english else russian
    val names = if (useRussian) englishNames else russianNamesInEnglish
    if (!names.containsMatchIn(donor) || preserveWording(donor) ||
        (selected != base && keepWord.containsMatchIn(selected))) return selected
    if (preserveWording(base) || base.contains('?') || donor.contains('?')) return selected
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

internal fun losesMixedName(first: String, second: String): Boolean {
    if (first.none { it in 'А'..'я' } || first.none { it in 'A'..'Z' || it in 'a'..'z' }) return false
    val revised = cleanTranscript(second, false)
    return sequenceOf(englishNames, russianNamesInEnglish).any { names ->
        names.findAll(first).any { !revised.contains(cleanTranscript(it.value, false), ignoreCase = true) }
    }
}
