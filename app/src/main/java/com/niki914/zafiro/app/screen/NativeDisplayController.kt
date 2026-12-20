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
import android.net.Uri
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

internal enum class StartAppResult { Ok, InUseOnMain, NotFound, Failed, Unsupported, Denied, Locked }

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

    suspend fun startApp(displayId: Int, packageName: String, browserUrl: String?): StartAppResult {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return StartAppResult.Failed
        val window = windows[displayId] ?: return StartAppResult.Failed
        return window.launchGate.withLock {
            withContext(Dispatchers.Main.immediate) {
                runCatchingCancellable {
                    launchInWindow(window, displayId, packageName, browserUrl)
                }.getOrDefault(StartAppResult.Failed)
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun launchInWindow(window: Window, id: Int, pkg: String, browserUrl: String?): StartAppResult {
        // Some devices ignore setLaunchDisplayId entirely when this feature is absent.
        val pm = context.packageManager
        if (!pm.hasSystemFeature(PackageManager.FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS)) {
            return StartAppResult.Unsupported
        }
        val intent = (if (browserUrl == null) pm.getLaunchIntentForPackage(pkg) else browserIntent(pm, pkg, browserUrl))
            ?: return StartAppResult.NotFound
        if (intent.component?.packageName != pkg) return StartAppResult.Failed
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        val manager = context.getSystemService(ActivityManager::class.java)
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        if (keyguard.isKeyguardLocked) return StartAppResult.Locked
        var denied = false
        val result = launchAndVerify(
            navigate = browserUrl != null,
            observe = {
                if (windows[id] !== window || display(id) == null || keyguard.isKeyguardLocked) {
                    NativePresence.Unavailable
                } else {
                    presence(id, pkg)
                }
            },
            launch = {
                if (!manager.isActivityStartAllowedOnDisplay(context, id, intent)) {
                    denied = true
                    false
                } else {
                    val options = ActivityOptions.makeBasic().setLaunchDisplayId(id)
                    try {
                        context.startActivity(intent, options.toBundle())
                        true
                    } catch (_: SecurityException) {
                        denied = true
                        false
                    }
                }
            },
        )
        return if (denied) StartAppResult.Denied else result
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
            if (main.isEmpty()) return NativePresence.Transition
            for (info in main) {
                val name = info.appPackage() ?: return NativePresence.Transition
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

// An app-specific deep link handler is not a browser. Resolve one general HTTPS
// activity inside the chosen package, then pin it to prevent a system chooser.
@Suppress("DEPRECATION")
internal fun browserIntent(pm: PackageManager, pkg: String, url: String): Intent? {
    if (pkg.isBlank() || !allowedWindowUrl(url)) return null
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url).normalizeScheme())
        .addCategory(Intent.CATEGORY_BROWSABLE)
        .setPackage(pkg)
    val flags = PackageManager.MATCH_DEFAULT_ONLY or PackageManager.GET_RESOLVED_FILTER
    val match = pm.queryIntentActivities(intent, flags).firstOrNull { candidate ->
        val info = candidate.activityInfo ?: return@firstOrNull false
        val filter = candidate.filter ?: return@firstOrNull false
        info.enabled && info.exported && info.packageName == pkg &&
            (filter.countDataAuthorities() == 0 ||
                (0 until filter.countDataAuthorities()).any { filter.getDataAuthority(it).host == "*" })
    } ?: return null
    return intent.setClassName(pkg, match.activityInfo.name)
}

internal enum class NativePresence { Unavailable, Transition, Main, Pending, Target }

// Android may accept startActivity but suppress a background launch. Require observable confirmation.
internal suspend fun launchAndVerify(
    observe: () -> NativePresence,
    navigate: Boolean = false,
    launch: () -> Boolean,
): StartAppResult {
    var launched = false
    repeat(32) { attempt ->
        when (val observed = observe()) {
            NativePresence.Unavailable -> return StartAppResult.Failed
            NativePresence.Main -> return StartAppResult.InUseOnMain
            // Accessibility can briefly lose the main root during app switches. Never
            // send an intent until its package is known again. Do not retry the launch.
            NativePresence.Transition -> if (!launched && attempt >= 4) return StartAppResult.Failed
            NativePresence.Target, NativePresence.Pending -> {
                // A visible browser still needs to receive every new URL.
                if (observed == NativePresence.Target && (!navigate || launched)) return StartAppResult.Ok
                if (!launched) {
                    if (!launch()) return StartAppResult.Failed
                    launched = true
                }
            }
        }
        if (attempt < 31) delay(when (attempt) {
            0 -> 40L
            1 -> 80L
            else -> 120L
        })
    }
    return StartAppResult.Failed
}
