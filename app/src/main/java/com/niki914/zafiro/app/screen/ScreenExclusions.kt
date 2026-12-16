package com.niki914.zafiro.app.screen

import android.content.Context
import com.niki914.zafiro.api.screen.ScreenRestrictions
import com.niki914.zafiro.api.screen.ShowTarget

private const val FILE = "zephyr_screen_control"
private const val KEY = "blocked_packages"

internal fun loadExclusions(context: Context) {
    ScreenRestrictions.replace(context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        .getStringSet(KEY, emptySet()).orEmpty())
}

internal fun saveExclusions(packages: Set<String>) {
    applicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
        .putStringSet(KEY, packages.toSet()).apply()
    ScreenRestrictions.replace(packages)
}

internal fun launchDenial(target: ShowTarget): String? = when (target) {
    is ShowTarget.PackageName -> ScreenRestrictions.denied(target.packageName.trim(), input = true)
    is ShowTarget.Uri -> when {
        target.uri.contains("android.settings.ACCESSIBILITY", ignoreCase = true) -> ScreenRestrictions.MANUAL
        else -> null
    }
    is ShowTarget.InAppPreview -> null
}
