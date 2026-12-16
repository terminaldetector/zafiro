package com.niki914.zafiro.api.screen

/** Computer Use policy only. Manual input and the Android service configuration stay under user control. */
object ScreenRestrictions {
    const val BLOCKED = "APP_BLOCKED"
    const val MANUAL = "MANUAL_SETTINGS_ONLY"
    private val settings = setOf(
        "com.android.settings", "com.google.android.settings", "com.miui.settings",
        "com.android.accessibilitymenu", "com.google.android.accessibility.accessibilitymenu",
    )
    @Volatile private var exclusions = emptySet<String>()
    @Volatile private var editor: String? = null

    fun blocked(): Set<String> = exclusions.toSet()
    fun replace(packages: Set<String>) { exclusions = packages.toSet() }
    fun protectEditor(packageName: String?) { editor = packageName }

    fun denied(packageName: String?, input: Boolean): String? = when {
        packageName.isNullOrBlank() -> "WINDOW_UNAVAILABLE"
        packageName in exclusions -> BLOCKED
        packageName == editor -> MANUAL
        // Android embeds accessibility toggles inside Settings fragments. Their class names,
        // view IDs and text vary by firmware and language. Never synthesize input there.
        input && packageName in settings -> MANUAL
        else -> null
    }
}
