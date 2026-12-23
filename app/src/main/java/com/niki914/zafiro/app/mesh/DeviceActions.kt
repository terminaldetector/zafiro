package com.niki914.zafiro.app.mesh

import android.app.KeyguardManager
import android.content.Context
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import com.niki914.zafiro.api.screen.ScreenRestrictions
import com.niki914.zafiro.app.parallel.PlayerAction
import com.niki914.zafiro.app.parallel.controlPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// No scripts, arbitrary intents or local model. Open is reachable only after review on the target.
internal suspend fun Context.performDeviceCommand(command: DeviceCommand, value: String): String {
    val audio = getSystemService(AudioManager::class.java)
    val guard = getSystemService(KeyguardManager::class.java)
    return when (command) {
        DeviceCommand.Status -> {
            val charge = getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            "android_api=${Build.VERSION.SDK_INT} battery=${charge.takeIf { it in 0..100 }} music=${audio.isMusicActive} locked=${guard.isDeviceLocked}"
        }
        DeviceCommand.Open -> withContext(Dispatchers.Main.immediate) {
            if (guard.isKeyguardLocked || guard.isDeviceLocked ||
                ScreenRestrictions.denied(value, input = true) != null || packageName == value) return@withContext "denied"
            val app = packageManager.getLaunchIntentForPackage(value)
                ?.takeIf { it.component?.packageName == value } ?: return@withContext "not_available"
            startActivity(app)
            "launch_requested"
        }
        DeviceCommand.Message -> "unsupported"
        else -> {
            if (audio.mode != AudioManager.MODE_NORMAL) return "call_active"
            val key = PlayerAction.entries.single { it.name.equals(command.wire, ignoreCase = true) }
            controlPlayer(key).message
        }
    }
}
