package com.niki914.zafiro.app.watch

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal fun JsonObject.argument(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()

internal data class WatchRule(
    val kind: String,
    val title: String,
    val source: String,
    val field: String,
    val match: String,
    val above: Double?,
    val below: Double?,
    val seconds: Int,
    val minutes: Int,
    val speak: Boolean,
    val titleOnly: Boolean = false,
    val brief: BriefTopic? = null,
) {
    fun readout(message: String): String = if (titleOnly) title else "$title. $message"

    companion object {
        fun parse(a: JsonObject): WatchRule {
            fun number(key: String) = if (key !in a) null else
                requireNotNull(a.argument(key).toDoubleOrNull()?.takeIf { it.isFinite() }) { "Invalid threshold." }
            fun int(key: String) = if (key !in a) 60 else
                requireNotNull(a.argument(key).toIntOrNull()) { "Invalid time." }
            val brief = if ("brief" in a) requireNotNull(BriefTopic.entries.find { it.wire == a.argument("brief") }) {
                "Unknown shift summary topic."
            } else null
            val rule = WatchRule(a.argument("kind"), a.argument("title"), a.argument("source"),
                a.argument("field"), a.argument("match"), number("above"), number("below"),
                int("interval_seconds"), int("duration_minutes"),
                "speak" in a && requireNotNull(a.argument("speak").toBooleanStrictOrNull()) { "Invalid speak." },
                "title_only" in a && requireNotNull(a.argument("title_only").toBooleanStrictOrNull()) { "Invalid title_only." }, brief)
            with(rule) {
                if (brief != null) {
                    require(kind == if (brief == BriefTopic.Build) "json" else "screen") { "Wrong source for summary." }
                    require(above == null && below == null) { "Summaries do not take numeric thresholds." }
                }
                require(title.length in 1..80 && match.length <= 120) { "Provide a short title and filter." }
                require(minutes in 1..1440 && seconds in 15..3600) { "Use 1–1440 minutes and 15–3600 seconds." }
                require(kind in setOf("json", "rss", "screen", "timer")) { "Unknown preset." }
                if (kind == "timer") {
                    require("duration_minutes" in a && source.isBlank() && match.isBlank()) { "Specify reminder duration." }
                } else {
                    require(minutes * 60 > seconds) { "Duration must exceed the polling interval." }
                }
                if (kind == "screen") {
                    require(source.matches(Regex("vd-[0-9]+")) && match.isNotBlank()) { "Specify virtual window and keyword." }
                }
                if (kind == "json" || kind == "rss") {
                    val url = source.toHttpUrlOrNull()
                    require(source.length <= 2048 && url != null && url.isHttps && url.username.isEmpty() &&
                        url.password.isEmpty() && url.fragment == null) { "Expected public HTTPS URL without credentials." }
                }
                if (kind == "json") {
                    require(field.length in 1..160 && field.split('.').none { it.isBlank() }) { "Specify a dotted field path." }
                    require(listOf(above, below, match.ifEmpty { null }).count { it != null } <= 1) { "Use one condition." }
                } else require(above == null && below == null && field.isEmpty()) { "Only JSON supports fields and thresholds." }
            }
            return rule
        }
    }
}

internal fun jsonValue(body: String, path: String): String {
    var item = Json.parseToJsonElement(body)
    for (key in path.split('.')) {
        item = when (val current = item) {
            is JsonObject -> current[key]
            is JsonArray -> key.toIntOrNull()?.let { current.getOrNull(it) }
            else -> null
        } ?: error("Field unavailable")
    }
    require(item is JsonPrimitive && item != JsonNull)
    return item.content.trim().also { require(it.length in 1..500) }
}

// Each successful sample advances one task's baseline. Failures never count as "disappeared".
internal class WatchChanges(private val rule: WatchRule) {
    private val seen = linkedSetOf<String>()
    private var previous: String? = null
    private var initialized = false
    private var matched = false

    var briefValue: BriefValue? = null
        private set

    fun update(values: List<String>): String? {
        rule.brief?.let { topic ->
            val raw = values.singleOrNull()
            val next = raw?.let(topic::decode)
            val notify = initialized && next != null && next != briefValue &&
                (rule.kind != "json" || rule.match.isEmpty() || rule.match.equals(raw, ignoreCase = true))
            initialized = true
            briefValue = next
            return if (notify) next?.key else null
        }
        val change = when (rule.kind) {
            "rss" -> {
                val fresh = values.filter {
                    if (!it.contains(rule.match, ignoreCase = true)) return@filter false
                    val known = seen.remove(it)
                    seen.add(it)
                    !known
                }
                while (seen.size > 512) seen.remove(seen.first())
                fresh.take(3).joinToString(". ").takeIf { it.isNotEmpty() }?.let {
                    if (fresh.size > 3) it.take(340) + " (+${fresh.size - 3})" else it
                }
            }
            "screen" -> {
                val label = values.firstOrNull { it.contains(rule.match, ignoreCase = true) }
                val changed = label != previous
                previous = label
                label.takeIf { changed }
            }
            "json" -> {
                val value = values.single()
                val condition = when {
                    rule.above != null -> value.finiteNumber() > rule.above
                    rule.below != null -> value.finiteNumber() < rule.below
                    rule.match.isNotEmpty() -> value.equals(rule.match, ignoreCase = true)
                    else -> null
                }
                val notify = if (condition != null) condition && !matched else previous != value
                matched = condition == true
                previous = value
                value.takeIf { notify }
            }
            else -> error("Not a polling task")
        }
        val send = initialized
        initialized = true
        return change?.takeIf { send }?.take(360)
    }

    private fun String.finiteNumber() = toDouble().also { require(it.isFinite()) }
}
