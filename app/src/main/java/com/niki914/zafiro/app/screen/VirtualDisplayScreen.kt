package com.niki914.zafiro.app.screen

import android.content.Context
import android.os.Build
import android.view.MotionEvent
import android.view.WindowManager
import com.niki914.zafiro.accessibility.port.A11yDisplayPort
import com.niki914.zafiro.accessibility.port.A11yDisplayScreen
import com.niki914.zafiro.accessibility.table.DisplayNodeTable
import com.niki914.zafiro.api.screen.ActResult
import com.niki914.zafiro.api.screen.ImageFrame
import com.niki914.zafiro.api.screen.ScreenAction
import com.niki914.zafiro.api.screen.ScreenId
import com.niki914.zafiro.api.screen.ScreenImageUnavailable
import com.niki914.zafiro.api.screen.ScreenInfo
import com.niki914.zafiro.api.screen.ScreenKind
import com.niki914.zafiro.api.screen.ScreenSnapshot
import com.niki914.zafiro.api.screen.ScreenTreeUnavailable
import com.niki914.zafiro.api.screen.ShowResult
import com.niki914.zafiro.api.screen.ShowTarget
import com.niki914.zafiro.api.screen.VirtualDisplayContext
import com.niki914.zafiro.api.screen.VirtualDisplayOrientation
import com.niki914.zafiro.api.util.runCatchingCancellable
import com.niki914.zafiro.business.application.ApplicationService
import com.niki914.zafiro.business.permission.Permission
import com.niki914.zafiro.business.permission.PermissionManager
import com.niki914.zafiro.business.permission.PermissionState
import com.niki914.zafiro.service.requireService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal sealed interface VirtualDisplayStage {
    data class AppPicker(val backgroundApp: Running? = null) : VirtualDisplayStage
    data class Launching(val packageName: String, val appName: String) : VirtualDisplayStage
    data class Running(val packageName: String, val appName: String) : VirtualDisplayStage
}

internal class VirtualDisplayScreen(
    private val frames: VirtualDisplayFrames,
    private val controller: NativeDisplayController,
    private val access: PhoneScreenAccess = PhoneScreenAccess(),
    @Volatile
    var ownerConversationId: String? = null,
    private val backgroundOnly: (String?) -> Boolean = { false },
) : A11yDisplayScreen(
    ScreenId("vd-${frames.displayId}"),
    ScreenKind.VirtualDisplay,
    A11yDisplayPort(frames.displayId),
    DisplayNodeTable(),
) {
    @Volatile private var browser: WindowBrowser? = null
    val hasBrowser: Boolean get() = browser != null
    @Volatile private var closed = false
    private val _stage = MutableStateFlow<VirtualDisplayStage>(VirtualDisplayStage.AppPicker())
    val stage: StateFlow<VirtualDisplayStage> = _stage.asStateFlow()

    fun info(): ScreenInfo = ScreenInfo(id, kind, frames.width, frames.height)

    fun currentContext(): VirtualDisplayContext {
        return when (val current = _stage.value) {
            is VirtualDisplayStage.Running -> VirtualDisplayContext(
                screenId = id,
                packageName = current.packageName,
                appName = current.appName,
            )
            is VirtualDisplayStage.Launching -> VirtualDisplayContext(
                screenId = id,
                packageName = current.packageName,
                appName = current.appName,
            )
            is VirtualDisplayStage.AppPicker -> current.backgroundApp?.let {
                VirtualDisplayContext(
                    screenId = id,
                    packageName = it.packageName,
                    appName = it.appName,
                )
            } ?: VirtualDisplayContext(screenId = id)
        }
    }

    private suspend fun prepare(need: PhoneScreenAccess.Need): PhoneScreenDenial? =
        if (backgroundOnly(ownerConversationId)) access.backgroundDenial() else access.prepare(need)

    override suspend fun captureSnapshot(afterAction: Boolean): ScreenSnapshot {
        prepare(PhoneScreenAccess.Need.Control)?.let { denied ->
            throw ScreenTreeUnavailable(denied.message)
        }
        return super.captureSnapshot(afterAction)
    }

    override suspend fun image(): ImageFrame {
        prepare(PhoneScreenAccess.Need.Capture)?.let { denied ->
            throw ScreenImageUnavailable(denied.code, denied.message)
        }
        if (browser != null) {
            com.niki914.zafiro.api.screen.ScreenRestrictions.denied(applicationContext().packageName, false)
                ?.let { throw ScreenImageUnavailable(it) }
        }
        return browser?.frame(id) ?: super.image()
    }

    override suspend fun act(action: ScreenAction): ActResult {
        prepare(PhoneScreenAccess.Need.Control)?.let { denied ->
            return ActResult.Failed(denied.code, null)
        }
        return super.act(action)
    }

    override suspend fun show(target: ShowTarget): ShowResult {
        launchDenial(target)?.let { return ShowResult.Failed(it) }
        prepare(PhoneScreenAccess.Need.OpenApp)?.let { denied ->
            return ShowResult.Failed(denied.code)
        }
        return when (target) {
            is ShowTarget.PackageName -> {
                if (browser != null) ShowResult.Failed("BROWSER_WINDOW_IN_USE") else launch(target.packageName, target.browserUrl)
            }
            is ShowTarget.Uri -> openWebsite(target.uri)
            is ShowTarget.InAppPreview -> ShowResult.Unsupported("in_app_preview")
        }
    }

    private suspend fun openWebsite(url: String): ShowResult = withContext(Dispatchers.Main.immediate) {
        if (!allowedWindowUrl(url)) return@withContext ShowResult.Failed("HTTPS_REQUIRED")
        if (browser == null && currentContext().packageName != null) return@withContext ShowResult.Failed("WINDOW_IN_USE")
        val display = controller.display(port.displayId)
        if (closed || display == null) return@withContext ShowResult.Failed("WINDOW_CLOSED")
        val app = applicationContext()
        runCatchingCancellable {
            val page = browser ?: WindowBrowser(app, display).also { browser = it }
            page.navigate(url)
            _stage.value = VirtualDisplayStage.Running(app.packageName, "Zephyr WebView")
            ShowResult.Shown("HTTPS navigation started. Check the page on this same window before reporting success.")
        }.getOrElse {
            browser?.close()
            browser = null
            _stage.value = VirtualDisplayStage.AppPicker()
            ShowResult.Failed("BROWSER_UNAVAILABLE")
        }
    }

    suspend fun closeBrowser() = withContext(NonCancellable + Dispatchers.Main.immediate) {
        closed = true
        browser?.close()
        browser = null
    }

    fun enterAppPicker() {
        val current = _stage.value
        val background = when (current) {
            is VirtualDisplayStage.Running -> current
            is VirtualDisplayStage.AppPicker -> current.backgroundApp
            is VirtualDisplayStage.Launching -> null
        }
        _stage.value = VirtualDisplayStage.AppPicker(backgroundApp = background)
    }

    fun returnFromAppPicker(): Boolean {
        val current = _stage.value as? VirtualDisplayStage.AppPicker ?: return false
        val target = current.backgroundApp ?: return false
        _stage.value = target
        return true
    }

    private suspend fun launch(packageName: String, browserUrl: String?): ShowResult {
        val previous = _stage.value
        // Do not warm the entire installed app catalog to get a single launch label.
        val resolvedName = currentContext().takeIf { it.packageName == packageName }?.appName
            ?: withContext(Dispatchers.IO) {
                runCatchingCancellable {
                    val pm = applicationContext().packageManager
                    @Suppress("DEPRECATION")
                    pm.getApplicationInfo(packageName, 0).loadLabel(pm).toString()
                }.getOrNull()?.takeIf { it.isNotBlank() } ?: packageName
            }
        launchDenial(ShowTarget.PackageName(packageName, browserUrl))?.let { return ShowResult.Failed(it) }
        _stage.value = VirtualDisplayStage.Launching(
            packageName = packageName,
            appName = resolvedName,
        )
        return when (val result = controller.startApp(port.displayId, packageName, browserUrl)) {
            StartAppResult.Ok -> {
                _stage.value = VirtualDisplayStage.Running(
                    packageName = packageName,
                    appName = resolvedName,
                )
                RecentVirtualDisplayAppsStore.record(packageName)
                ShowResult.Shown(if (browserUrl == null) packageName else
                    "Browser observed on this window. Verify the requested page before reporting success.")
            }
            StartAppResult.InUseOnMain -> {
                restoreStageAfterLaunchFailure(previous)
                ShowResult.Failed("IN_USE_ON_MAIN")
            }
            StartAppResult.NotFound -> {
                restoreStageAfterLaunchFailure(previous)
                ShowResult.Failed(if (browserUrl == null) "APP_NOT_FOUND" else "BROWSER_UNAVAILABLE")
            }
            StartAppResult.Unsupported, StartAppResult.Denied, StartAppResult.Locked -> {
                restoreStageAfterLaunchFailure(previous)
                ShowResult.Failed(when (result) {
                    StartAppResult.Unsupported -> "SECONDARY_ACTIVITIES_UNSUPPORTED"
                    StartAppResult.Locked -> "DEVICE_LOCKED"
                    else -> "SECONDARY_ACTIVITY_DENIED"
                })
            }
            StartAppResult.Failed -> {
                restoreStageAfterLaunchFailure(previous)
                ShowResult.Failed("SECONDARY_DISPLAY_NOT_CONFIRMED")
            }
        }
    }

    private fun restoreStageAfterLaunchFailure(previous: VirtualDisplayStage) {
        _stage.value = when (previous) {
            is VirtualDisplayStage.Launching -> VirtualDisplayStage.AppPicker()
            else -> previous
        }
    }

    fun preview() = frames.frames

    fun setHighQuality(enabled: Boolean) = frames.setHighQuality(enabled)

    fun setPaused(isPaused: Boolean) {
        frames.setPaused(isPaused)
        if (!isPaused) browser?.requestPreviewFrame()
    }

    val width: Int get() = frames.width
    val height: Int get() = frames.height

    fun injectTouch(event: MotionEvent) = controller.injectTouch(frames.displayId, event)

    fun closeLocal() = frames.release()
}

internal fun virtualDisplaySize(
    context: Context,
    orientation: VirtualDisplayOrientation = VirtualDisplayOrientation.Portrait,
): Triple<Int, Int, Int> {
    val manager = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    val (width, height) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && manager != null) {
        val bounds = manager.maximumWindowMetrics.bounds
        bounds.width() to bounds.height()
    } else {
        val metrics = context.resources.displayMetrics
        metrics.widthPixels to metrics.heightPixels
    }
    val dpi = context.resources.configuration.densityDpi
    return when (orientation) {
        VirtualDisplayOrientation.Portrait -> Triple(width, height, dpi)
        VirtualDisplayOrientation.Landscape -> {
            val longPx = maxOf(width, height)
            val shortPx = minOf(width, height)
            val landscapeDpi = (shortPx * 160 / LANDSCAPE_SMALLEST_WIDTH_DP).coerceAtLeast(MIN_DPI)
            Triple(longPx, shortPx, landscapeDpi)
        }
    }
}

private const val LANDSCAPE_SMALLEST_WIDTH_DP = 720
private const val MIN_DPI = 120

internal suspend fun permissionGranted(permission: Permission): Boolean {
    val manager = requireService<PermissionManager>()
    if (manager.status(permission) == PermissionState.GRANTED) return true
    return manager.request(permission).finalState == PermissionState.GRANTED
}

internal fun applicationContext(): Context = requireService<ApplicationService>().getApplication()
