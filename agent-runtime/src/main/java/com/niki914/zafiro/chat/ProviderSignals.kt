package com.niki914.zafiro.chat

import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

enum class ProviderIssue(val status: Int, val defaultDelayMs: Long) {
    InvalidKey(401, 300_000), Balance(402, 300_000), Limit(429, 30_000), Unavailable(503, 30_000)
}

private fun JsonObject.field(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull

// Parse provider envelopes only. Text deltas, tool parameters and assistant messages are never signals.
object ProviderSignals {
    fun http(status: Int, body: String = ""): ProviderIssue? = when (status) {
        401 -> ProviderIssue.InvalidKey
        402 -> ProviderIssue.Balance
        429 -> ProviderIssue.Limit
        502, 503, 529 -> ProviderIssue.Unavailable
        400, 403, 404, 409, 422, 500 -> error(body, httpError = true)
        else -> null
    }

    fun error(body: String, httpError: Boolean = false): ProviderIssue? {
        if (body.length !in 2..65536) return null
        val root = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return null
        val response = root["response"] as? JsonObject
        val nested = root["error"] ?: response?.get("error") ?: (response?.get("status_details") as? JsonObject)?.get("error")
        val error = nested as? JsonObject ?: if (httpError || root.field("type") == "error") root else null
        val code = listOfNotNull(error?.field("code"), error?.field("type"), error?.field("status"))
            .map { it.lowercase().replace('-', '_') }
        val message = (error?.field("message") ?: (nested as? JsonPrimitive)?.contentOrNull).orEmpty().lowercase()
        return when {
            code.any { it in balances } || listOf("insufficient balance", "insufficient credits", "credit balance is too low",
                "exceeded your current quota", "insufficient quota", "недостаточно средств", "исчерпана квота").any { it in message } ->
                ProviderIssue.Balance
            code.any { it in invalidKeys } || listOf("invalid api key", "incorrect api key", "api key expired").any { it in message } ->
                ProviderIssue.InvalidKey
            code.any { it in limits } || listOf("rate limit exceeded", "rate limit reached", "too many requests").any { it in message } ->
                ProviderIssue.Limit
            code.any { it in outages } -> ProviderIssue.Unavailable
            else -> null
        }
    }

    private val balances = setOf("402", "insufficient_quota", "insufficient_balance", "insufficient_credits",
        "quota_exceeded", "billing_hard_limit_reached", "payment_required", "credit_balance_too_low")
    private val invalidKeys = setOf("401", "invalid_api_key", "invalid_key", "api_key_expired", "key_expired",
        "authentication_error", "invalid_authentication", "unauthenticated", "invalid_token", "expired_token")
    private val limits = setOf("429", "rate_limit_exceeded", "rate_limit_error", "too_many_requests", "resource_exhausted")
    private val outages = setOf("502", "503", "529", "overloaded_error", "server_overloaded",
        "service_unavailable", "model_unavailable", "model_not_found", "unavailable")
    private val remaining = setOf("x-ratelimit-remaining", "x-ratelimit-remaining-requests", "x-ratelimit-remaining-tokens",
        "anthropic-ratelimit-requests-remaining", "anthropic-ratelimit-tokens-remaining", "ratelimit-remaining")

    fun depleted(headers: Map<String, String>): Boolean =
        headers.any { (key, value) -> key.lowercase() in remaining && value.trim().toLongOrNull() == 0L }

    fun delayMs(issue: ProviderIssue, headers: Map<String, String>, now: Long = System.currentTimeMillis()): Long {
        val values = headers.mapKeys { it.key.lowercase() }
        val retry = values["retry-after"]?.trim()
        val explicit = values["retry-after-ms"]?.trim()?.toLongOrNull()
            ?: retry?.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { (it * 1000).toLong() }
            ?: retry?.let { runCatching { ZonedDateTime.parse(it, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - now }.getOrNull() }
        val reset = if (issue == ProviderIssue.Limit) values.entries.mapNotNull { (key, value) ->
            if (!key.contains("ratelimit") || !key.contains("reset")) return@mapNotNull null
            val left = values[key.replace("reset", "remaining")]?.trim()?.toLongOrNull()
            if (left != null && left > 0) return@mapNotNull null
            resetMillis(value.trim(), now)
        }.filter { it > 0 }.maxOrNull() else null
        return (explicit ?: reset ?: issue.defaultDelayMs).coerceIn(1000L, 86_400_000L)
    }

    private val interval = Regex("""(?:(\d+)h)?(?:(\d+)m)?(?:(\d+(?:\.\d+)?)s)?(?:(\d+)ms)?""")

    private fun resetMillis(value: String, now: Long): Long? {
        value.toLongOrNull()?.let { seconds ->
            return when {
                seconds >= 1_000_000_000_000 -> seconds - now
                seconds >= 1_000_000_000 -> seconds * 1000 - now
                else -> seconds * 1000
            }
        }
        interval.matchEntire(value)?.destructured?.let { (h, m, s, ms) ->
            return ((h.toDoubleOrNull() ?: 0.0) * 3_600_000 + (m.toDoubleOrNull() ?: 0.0) * 60_000 +
                (s.toDoubleOrNull() ?: 0.0) * 1000 + (ms.toDoubleOrNull() ?: 0.0)).toLong()
        }
        return runCatching { Instant.parse(value).toEpochMilli() - now }.getOrNull()
    }
}

// Observe complete SSE data fields, leaving the original stream intact for the selected protocol.
internal class StreamSignals {
    private var errorEvent = false
    private var first: String? = null
    private var rest: StringBuilder? = null
    private var oversized = false

    fun line(raw: String?): ProviderIssue? {
        if (raw == null) return null
        if (raw.isEmpty()) return finish()
        if (raw.startsWith("event:")) errorEvent = raw.substringAfter(':').trim() == "error"
        if (raw.startsWith('{') && first == null) return ProviderSignals.error(raw)
        if (!raw.startsWith("data:") || oversized) return null
        val part = raw.substringAfter(':').trimStart()
        if (part.length + (rest?.length ?: first?.length ?: 0) > 65536) {
            oversized = true
        } else if (first == null) {
            first = part
        } else {
            rest = (rest ?: StringBuilder(first!!)).append('\n').append(part)
        }
        return null
    }

    fun finish(): ProviderIssue? {
        val data = rest?.toString() ?: first
        val alert = if (!oversized && data != null && (errorEvent || data.contains("\"error\""))) {
            ProviderSignals.error(data, httpError = errorEvent)
        } else null
        errorEvent = false
        first = null
        rest = null
        oversized = false
        return alert
    }
}
