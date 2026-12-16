package com.niki914.zafiro.app.screen

import android.accessibilityservice.AccessibilityService
import android.app.ActivityManager
import android.app.ActivityOptions
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Build
import android.view.Display
import android.view.MotionEvent
import android.view.Surface
import android.view.accessibility.AccessibilityWindowInfo
import androidx.annotation.RequiresApi
import com.niki914.zafiro.accessibility.driver.SystemAccessibilityDriver
import com.niki914.zafiro.api.util.runCatchingCancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

internal enum class StartAppResult { Ok, InUseOnMain, NotFound, Failed }

/** Private, app-owned displays. No projection, screen mirroring, privileged input or shell. */
internal class NativeDisplayController(private val context: Context) {
    private class Window(val virtual: VirtualDisplay, val width: Int, val height: Int) {
        val launchGate = Mutex()
        val touches = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var down: Press? = null

        fun dispose() {
            touches.cancel()
            runCatchingCancellable { virtual.release() }
        }
    }

    private data class Press(val x: Float, val y: Float, val time: Long)
    private val windows = ConcurrentHashMap<Int, Window>()

    fun display(id: Int): Display? = windows[id]?.virtual?.display?.takeIf { it.isValid }

    suspend fun create(surface: Surface, width: Int, height: Int, dpi: Int): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || !surface.isValid ||
            width <= 0 || height <= 0 || dpi <= 0) return -1
        val virtual = runCatchingCancellable {
            context.getSystemService(DisplayManager::class.java).createVirtualDisplay(
                "Zephyr", width, height, dpi, surface,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION,
            )
        }.getOrNull() ?: return -1
        val id = virtual.display.displayId
        val window = Window(virtual, width, height)
        if (id <= Display.DEFAULT_DISPLAY || !virtual.display.isValid || windows.putIfAbsent(id, window) != null) {
            window.dispose()
            return -1
        }
        return id
    }

    suspend fun release(displayId: Int) {
        // Remove on the launch dispatcher so a display cannot disappear between policy check and start.
        withContext(NonCancellable + Dispatchers.Main.immediate) { windows.remove(displayId)?.dispose() }
    }

    fun close() {
        windows.keys.forEach { windows.remove(it)?.dispose() }
    }

    suspend fun startApp(displayId: Int, packageName: String): StartAppResult {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return StartAppResult.Failed
        val window = windows[displayId] ?: return StartAppResult.Failed
        return window.launchGate.withLock {
            withContext(Dispatchers.Main.immediate) {
                runCatchingCancellable {
                    launchInWindow(window, displayId, packageName)
                }.getOrDefault(StartAppResult.Failed)
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun launchInWindow(window: Window, id: Int, pkg: String): StartAppResult {
        // Some devices ignore setLaunchDisplayId entirely when this feature is absent.
        val pm = context.packageManager
        if (!pm.hasSystemFeature(PackageManager.FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS)) {
            return StartAppResult.Failed
        }
        val intent = pm.getLaunchIntentForPackage(pkg) ?: return StartAppResult.NotFound
        if (intent.component?.packageName != pkg) return StartAppResult.Failed
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        val manager = context.getSystemService(ActivityManager::class.java)
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        return launchAndVerify(
            observe = {
                if (windows[id] !== window || display(id) == null || keyguard.isKeyguardLocked) {
                    NativePresence.Unavailable
                } else {
                    presence(id, pkg)
                }
            },
            launch = {
                if (!manager.isActivityStartAllowedOnDisplay(context, id, intent)) false
                else {
                    val options = ActivityOptions.makeBasic().setLaunchDisplayId(id)
                    context.startActivity(intent, options.toBundle())
                    true
                }
            },
        )
    }

    @RequiresApi(Build.VERSION_CODES.R)
    @Suppress("DEPRECATION")
    private fun presence(id: Int, pkg: String): NativePresence {
        val service = SystemAccessibilityDriver.serviceContext as? AccessibilityService
            ?: return NativePresence.Unavailable
        // Inspect only application package names. rootInActiveWindow can belong to another display.
        val displays = service.windowsOnAllDisplays
        try {
            val main = displays[Display.DEFAULT_DISPLAY].orEmpty()
                .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            if (main.isEmpty()) return NativePresence.Unavailable
            for (info in main) {
                val name = info.appPackage() ?: return NativePresence.Unavailable
                if (name == pkg) return NativePresence.Main
            }
            val top = displays[id].orEmpty().firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            return if (top?.appPackage() == pkg) NativePresence.Target else NativePresence.Pending
        } finally {
            for (i in 0 until displays.size()) displays.valueAt(i).forEach { it.recycle() }
        }
    }

    @Suppress("DEPRECATION")
    private fun AccessibilityWindowInfo.appPackage(): String? {
        val node = root ?: return null
        return try { node.packageName?.toString() } finally { node.recycle() }
    }

    // The preview recycles its MotionEvent immediately after this call. Hold only scalar values.
    fun injectTouch(displayId: Int, event: MotionEvent) {
        val window = windows[displayId] ?: return
        if (event.pointerCount != 1 || event.actionMasked == MotionEvent.ACTION_CANCEL ||
            !event.x.isFinite() || !event.y.isFinite()) {
            window.down = null
            return
        }
        val x = event.x.coerceIn(0f, (window.width - 1).toFloat())
        val y = event.y.coerceIn(0f, (window.height - 1).toFloat())
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> window.down = Press(x, y, event.eventTime)
            MotionEvent.ACTION_UP -> {
                val start = window.down ?: return
                window.down = null
                val duration = (event.eventTime - start.time).coerceIn(40L, 2_000L)
                window.touches.launch {
                    if (windows[displayId] !== window || display(displayId) == null) return@launch
                    runCatchingCancellable {
                        if (!context.getSystemService(KeyguardManager::class.java).isKeyguardLocked) {
                            SystemAccessibilityDriver.dispatchGesture(displayId, start.x, start.y, x, y, duration)
                        }
                    }
                }
            }
        }
    }
}

internal enum class NativePresence { Unavailable, Main, Pending, Target }

// Android may accept startActivity but suppress a background launch. Require observable confirmation.
internal suspend fun launchAndVerify(
    observe: () -> NativePresence,
    launch: () -> Boolean,
): StartAppResult {
    repeat(31) { attempt ->
        when (observe()) {
            NativePresence.Unavailable -> return StartAppResult.Failed
            NativePresence.Main -> return StartAppResult.InUseOnMain
            NativePresence.Target -> return StartAppResult.Ok
            NativePresence.Pending -> {
                if (attempt == 0 && !launch()) return StartAppResult.Failed
                if (attempt < 30) delay(120)
            }
        }
    }
    return StartAppResult.Failed
}
