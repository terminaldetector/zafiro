package com.niki914.okia.loop

import java.util.concurrent.atomic.AtomicReference

/** Bound to a single run. Closing and checking for the final user update must be atomic. */
class TurnUpdates {
    private val pending = AtomicReference<String?>("")
    internal val hasPending get() = !pending.get().isNullOrEmpty()

    fun offer(text: String): Boolean {
        if (text.isBlank() || text.length > 2000) return false
        while (true) {
            val previous = pending.get() ?: return false
            val combined = if (previous.isEmpty()) text else "$previous\n$text"
            if (combined.length > 8000) return false
            if (pending.compareAndSet(previous, combined)) return true
        }
    }

    internal fun take(finishing: Boolean): String? {
        while (true) {
            val current = pending.get() ?: return null
            val next = if (finishing && current.isEmpty()) null else ""
            if (pending.compareAndSet(current, next)) return current.ifEmpty { null }
        }
    }

    fun close() { pending.set(null) }
}
