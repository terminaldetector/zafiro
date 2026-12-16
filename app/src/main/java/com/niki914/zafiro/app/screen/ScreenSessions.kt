package com.niki914.zafiro.app.screen

import com.niki914.zafiro.api.screen.ScreenId
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

/** The first tool touching the phone holds it for its turn. Other owners can keep using their own windows. */
internal class ScreenSessions {
    private val turns = ConcurrentHashMap<String, Boolean>()
    private val phoneOwner = AtomicReference<String?>(null)

    fun begin(owner: String, background: Boolean) {
        turns[owner] = background
    }

    fun end(owner: String) {
        val held = phoneOwner.get()
        if (held == owner) phoneOwner.compareAndSet(held, null)
        turns.remove(owner)
    }

    fun backgroundOnly(owner: String?): Boolean = owner != null && turns[owner] == true

    fun available(owner: String?): Boolean {
        val held = phoneOwner.get()
        return !backgroundOnly(owner) && (held == null || held == owner)
    }

    fun acquire(owner: String?): Boolean {
        if (!available(owner)) return false
        if (owner == null || !turns.containsKey(owner)) return true
        return phoneOwner.compareAndSet(null, owner) || phoneOwner.get() == owner
    }

    fun mayRestore(
        owner: String,
        foreground: String?,
        selected: ScreenId?,
        requested: ScreenId,
        visible: Boolean,
    ): Boolean = visible && foreground == owner && selected == requested && !backgroundOnly(owner)
}
