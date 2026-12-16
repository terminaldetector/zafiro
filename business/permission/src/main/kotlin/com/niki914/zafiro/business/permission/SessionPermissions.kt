package com.niki914.zafiro.business.permission

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/** The foreground UI owns the Android ActivityResult launch. Services only verify current grants. */
object SessionPermissions {
    fun voiceRequest(): Array<String> = if (Build.VERSION.SDK_INT >= 33) {
        arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
    } else arrayOf(Manifest.permission.RECORD_AUDIO)

    // Notification permission is optional. Audio permission is mandatory, including on service restart.
    fun canRecord(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun meshRequest(): Array<String> = arrayOf(
        Manifest.permission.BLUETOOTH_ADVERTISE,
        Manifest.permission.BLUETOOTH_CONNECT,
        Manifest.permission.BLUETOOTH_SCAN,
    )

    fun canUseMeshBluetooth(context: Context): Boolean = Build.VERSION.SDK_INT >= 31 &&
        meshRequest().all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
}
