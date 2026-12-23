package com.niki914.zafiro.chat

import com.niki914.okia.transport.HttpEngine
import com.niki914.okia.transport.OkHttpEngine
import com.niki914.zafiro.settings.model.RuntimeLlmConfig
import com.niki914.zafiro.settings.model.FallbackProvider
import okhttp3.OkHttpClient
import java.security.MessageDigest

// Session rebuilds and parallel conversations share the cursor, never a global copy of the secrets.
private object ProviderCursors {
    private val pools = linkedMapOf<List<Byte>, KeyCursor>()

    @Synchronized
    fun get(endpoint: String, keys: List<String>): KeyCursor {
        val digest = MessageDigest.getInstance("SHA-256")
        for (field in listOf(endpoint) + keys) {
            digest.update(field.length.toString().toByteArray())
            digest.update(':'.code.toByte())
            digest.update(field.toByteArray())
        }
        val id = digest.digest().toList()
        return pools.getOrPut(id) {
            if (pools.size >= 64) pools.remove(pools.keys.first())
            KeyCursor(keys.size)
        }
    }
}

internal class KeyCursor(size: Int, private val now: () -> Long = { System.nanoTime() / 1_000_000L }) {
    private val availableAt = LongArray(size) { Long.MIN_VALUE }
    private var next = 0

    @Synchronized
    fun take(tried: Set<Int>, preferred: Int): Int? {
        val time = now()
        if (preferred in availableAt.indices && preferred !in tried && time >= availableAt[preferred]) return preferred
        for (offset in availableAt.indices) {
            val index = (next + offset) % availableAt.size
            if (index !in tried && time >= availableAt[index]) {
                next = (index + 1) % availableAt.size
                return index
            }
        }
        return null
    }

    @Synchronized
    fun rest(index: Int, delayMs: Long, all: Boolean) {
        val until = now() + delayMs
        if (all) availableAt.indices.forEach { availableAt[it] = maxOf(availableAt[it], until) }
        else availableAt[index] = maxOf(availableAt[index], until)
    }
}

// One pass per logical request. Realtime sockets can keep their working key until the provider rejects it.
class ProviderKeyAttempts internal constructor(
    private val keys: List<String>, private val cursor: KeyCursor,
) {
    constructor(endpoint: String, keys: List<String>) : this(
        keys.distinct(), ProviderCursors.get(endpoint, keys.distinct())
    )

    private val tried = mutableSetOf<Int>()
    private var current = -1

    fun next(preferred: String? = null): String? {
        val index = cursor.take(tried, preferred?.let(keys::indexOf) ?: -1) ?: return null
        tried.add(index)
        current = index
        return keys[index]
    }

    fun pause(issue: ProviderIssue, headers: Map<String, String> = emptyMap()) {
        if (current >= 0) cursor.rest(current, ProviderSignals.delayMs(issue, headers), issue == ProviderIssue.Unavailable)
    }
}

internal fun String.isCredential() = equals("Authorization", true) || equals("x-api-key", true)

private val poolClient by lazy {
    OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()
}

internal fun ResolvedLlmConfig.pooledEngine(): HttpEngine? =
    pooledEngine(endpoint, apiKey, additionalApiKeys, headers, proxy, fallback)

// A connection check must verify the selected profile, never a backup.
internal fun RuntimeLlmConfig.pooledEngine(): HttpEngine? =
    pooledEngine(endpoint, apiKey, additionalApiKeys, headers, proxy, null)

private fun pooledEngine(
    endpoint: String, primary: String, extra: List<String>, headers: Map<String, String>, proxy: String,
    fallback: FallbackProvider?,
): HttpEngine? {
    if (fallback == null && (extra.isEmpty() || primary.isBlank() || headers.keys.any { it.isCredential() })) return null
    return ProviderKeyEngine(OkHttpEngine(poolClient, proxy), endpoint, primary, extra, fallback,
        fallback?.let { OkHttpEngine(poolClient, it.proxy) })
}
