package com.niki914.zafiro.app.screen

import com.niki914.zafiro.api.screen.ScreenId
import java.util.concurrent.ConcurrentHashMap

/** Tool access and user-requested preview are independent of the lifetime of the virtual display. */
internal class ScreenSessions {
    private val background = ConcurrentHashMap.newKeySet<String>()

    fun setBackgroundOnly(owner: String, enabled: Boolean) {
        if (enabled) background.add(owner) else background.remove(owner)
    }

    fun backgroundOnly(owner: String?): Boolean = owner != null && owner in background

    fun mayRestore(
        owner: String,
        foreground: String?,
        selected: ScreenId?,
        requested: ScreenId,
        visible: Boolean,
    ): Boolean = visible && foreground == owner && selected == requested && !backgroundOnly(owner)
}
