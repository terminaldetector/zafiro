package com.niki914.zafiro.app.trigger

private val codeFence = Regex("(?s)```.*?(?:```|$)")
private val link = Regex("\\[([^]]+)]\\(https?://[^)]*\\)")
private val url = Regex("https?://\\S+")
private val markdown = Regex("[*`#_]+")
private val spaces = Regex("\\s+")

internal fun spokenText(raw: String): String = raw.replace(codeFence, " ")
    .replace(link, "$1").replace(url, " ").replace(markdown, " ").replace(spaces, " ").trim()

internal fun speechSegments(text: String): Sequence<String> = sequence {
    var rest = text.trim()
    var limit = 76
    while (rest.isNotEmpty()) {
        val end = if (rest.length <= limit) rest.length else {
            val split = rest.take(limit).lastIndexOfAny(charArrayOf('.', '!', '?', ',', '\n'))
            if (split >= 20) split + 1 else rest.lastIndexOf(' ', limit).takeIf { it > 0 } ?: limit
        }
        val safeEnd = if (rest[end - 1].isHighSurrogate() && end < rest.length) end - 1 else end
        val part = rest.take(safeEnd)
        if (part.any { it.isLetterOrDigit() }) yield(part)
        rest = rest.drop(safeEnd).trimStart()
        limit = 155
    }
}

internal class SpokenStream {
    private var pending = ""
    fun push(delta: String, final: Boolean = false): List<String> {
        pending += delta
        val result = mutableListOf<String>()
        while (pending.isNotBlank()) {
            val cut = pending.indexOfAny(charArrayOf('!', '?', '\n', '.'), 8)
            val size = when {
                cut >= 0 -> cut + 1
                pending.length > 112 -> pending.lastIndexOf(' ', 112).takeIf { it > 0 } ?: 112
                final -> pending.length
                else -> break
            }
            result.add(pending.take(size).trim())
            pending = pending.drop(size).trimStart()
        }
        return result
    }
}
