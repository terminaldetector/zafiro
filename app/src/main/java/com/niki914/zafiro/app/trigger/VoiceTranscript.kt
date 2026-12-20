package com.niki914.zafiro.app.trigger

// Only final utterances reach this formatter. No fuzzy substitutions or changes to command parsing.
private val literalSpeech = Regex(
    """(?<![\p{L}\p{N}_])(?:дословно|буквально|слово в слово|как есть|диктов\p{L}*|процитируй|запиши|напиши|""" +
        """введи|напечата\p{L}*|отправь|скопируй|адрес\p{L}*|пароль|логин|""" +
        """verbatim|literally|exactly|as is|word for word|dictat\p{L}*|quote|type|write|send|copy|address|password|username)(?![\p{L}\p{N}_])""",
    RegexOption.IGNORE_CASE,
)
private val structuredText = Regex("""[\n\r@#/:\\`"«»“”]|\S\.\S""")

private val technicalContext = Regex(
    """(?<![\p{L}\p{N}_])(?:модел\p{L}*|нейросет\p{L}*|провайдер\p{L}*|агент\p{L}*|пакет\p{L}*|приложени\p{L}*|""" +
        """телефон\p{L}*|верси\p{L}*|систем\p{L}*|настрой\p{L}*|подключ\p{L}*|устройств\p{L}*|""" +
        """model|models|agent|provider|app|phone|device|connect|pair|settings|version|os|llm|api|апи|sdk)(?![\p{L}\p{N}_])""",
    RegexOption.IGNORE_CASE,
)

private class Brand(val name: String, forms: String) {
    // Require a complete spoken phrase, never replace part of an identifier.
    val pattern = Regex("""(?<!\S)(?:$forms)(?=[\s.,!?…)]|$)""", RegexOption.IGNORE_CASE)
}

private val sharedNames = listOf(
    Brand("YouTube Music", "(?:you *tube|ют[ую]б) +(?:music|м[ьюу]+з[иы]к)"),
    Brand("YouTube", "you *tube|ют[ую]б"),
    Brand("Google Maps", "(?:google|гугл) +(?:maps|м[эе]пс)"),
    Brand("Google Play", "(?:google|гугл) +(?:play|плей)"),
    Brand("GitHub Actions", "(?:git *hub|гит *хаб) +(?:actions|[эе]кш[еэ]н[сз])"),
    Brand("OpenAI", "(?:open|опен) +(?:a *i|эй *ай)|openai"),
    Brand("Spotify", "spotify|спотифай"),
    Brand("Telegram", "telegram|телеграмм?"),
    Brand("ВкусВилл", "вкус[ -]?вилл?|vkusvill"),
    Brand("Zephyr Mesh", "zephyr +mesh"),
    Brand("BitChat", "bit *chat"),
    Brand("Qwen", "qwen"),
    Brand("API", "a *p *i"),
    Brand("MCP", "m *c *p"),
    Brand("Bluetooth", "bluetooth"),
    Brand("Wi-Fi", "wi[ -]*fi"),
    Brand("GitHub", "git *hub"),
    Brand("ChatGPT", "chat *g *p *t"),
)

private val russianNames = listOf(
    Brand("Zephyr Mesh", "(?:зефир|zephyr) +(?:м[еэ]ш|mesh)"),
    Brand("computer use", "компьют(?:ер)? +ю[зс]"),
    Brand("BitChat", "бит *ч[аэ]т"),
    Brand("API", "апи|(?:эй|а) +пи +ай"),
    Brand("MCP", "эм +си +пи"),
    Brand("Bluetooth", "блю *ту[зст]"),
    Brand("Wi-Fi", "вай[ -]*фай"),
    Brand("GitHub", "гит *хаб"),
    Brand("ChatGPT", "(?:чат|chat) *(?:джи *пи *ти|g *p *t)"),
)

private val ambiguousNames = listOf(
    Brand("Android", "андроид|android"),
    Brand("Qwen", "кв[еэ]н|кью *[эе]н"),
    Brand("Bluetooth", "blue +tooth"),
)

internal fun preserveWording(text: String) = structuredText.containsMatchIn(text) || literalSpeech.containsMatchIn(text)

internal fun cleanTranscript(text: String, english: Boolean): String {
    if (preserveWording(text)) return text
    var result = text
    fun applyNames(names: List<Brand>) {
        for (brand in names) result = brand.pattern.replace(result, brand.name)
    }
    applyNames(sharedNames)
    if (!english || text.any { it in 'А'..'я' }) applyNames(russianNames)
    if (technicalContext.containsMatchIn(text)) applyNames(ambiguousNames)
    return result
}

private val unfinishedEndings = setOf(',', ':', '…', '—')
private val trailingConnectors = setOf(
    "и", "а", "но", "или", "либо", "если", "что", "чтобы", "когда", "пока", "потому", "например",
    "для", "от", "до", "с", "со", "к", "ко", "у", "без", "в", "во", "о", "об", "на", "через", "по",
    "из", "под", "про", "за", "перед", "после", "между", "не", "ни", "кроме", "только", "вместо",
    "and", "or", "but", "if", "that", "when", "because", "while", "then", "for", "from", "to", "with",
    "without", "through", "of", "on", "at", "by", "in", "about", "the", "a", "an", "not", "don't", "don’t",
    "except", "unless", "only", "before", "after",
)

/** Additional grace period after the recognizer has already detected the end of speech. */
internal fun transcriptWaitMs(text: String): Long {
    val phrase = text.trim()
    val word = phrase.substring(phrase.indexOfLast { it.isWhitespace() } + 1)
    val tail = word.trimEnd('.', ',', '?', '!', '…', ':').lowercase()
    return when {
        tail in trailingConnectors || phrase.lastOrNull() in unfinishedEndings || phrase.endsWith("...") -> 1100L
        word == phrase -> 600L
        else -> 0L
    }
}

/**
 * Confirm a shared decoder endpoint before resetting either stream. A user can start
 * the next word while a decoder is still processing the preceding silence. Measure
 * in microphone samples so a slow inference never counts as a pause.
 */
internal class VoiceEndpoint(private val sampleRate: Int) {
    private var previous = ""
    private var stable = 0
    private var held = 0
    private var quiet = 0
    private var floor = Float.MAX_VALUE

    fun reset() {
        previous = ""
        stable = 0
        held = 0
        quiet = 0
        floor = Float.MAX_VALUE
    }

    fun accept(text: String, endpoint: Boolean, rms: Float, samples: Int): Boolean {
        // A rise above the ambient level can delay a final, never create one.
        floor = minOf(rms, floor * 1.1f + 0.0002f)
        quiet = if (rms > maxOf(0.008f, floor * 3f)) 0 else quiet + samples
        stable = if (text == previous) stable + samples else 0
        previous = text
        if (!endpoint) {
            held = 0
            return false
        }
        if (text.isEmpty()) return true
        // One extra decoder chunk for a fragment or possible continuation. Bound
        // the delay even if a fan, music or our own playback keeps the room loud.
        if (held >= sampleRate * 36 / 100) return true
        if (held == 0 && stable >= sampleRate / 5 && quiet >= sampleRate / 5 && transcriptWaitMs(text) == 0L) {
            return true
        }
        held += samples
        return false
    }
}
