package com.niki914.zafiro.app.screen

import android.app.KeyguardManager
import android.content.Intent
import android.os.PowerManager
import com.niki914.zafiro.accessibility.port.A11yDisplayScreen
import com.niki914.zafiro.accessibility.port.DefaultDisplayPort
import com.niki914.zafiro.accessibility.table.DisplayNodeTable
import com.niki914.zafiro.api.screen.ActResult
import com.niki914.zafiro.api.screen.ImageFrame
import com.niki914.zafiro.api.screen.NodeInfo
import com.niki914.zafiro.api.screen.PhoneScreenId
import com.niki914.zafiro.api.screen.ScreenAction
import com.niki914.zafiro.api.screen.ScreenImageUnavailable
import com.niki914.zafiro.api.screen.ScreenInfo
import com.niki914.zafiro.api.screen.ScreenKind
import com.niki914.zafiro.api.screen.ScreenSnapshot
import com.niki914.zafiro.api.screen.ScreenTreeUnavailable
import com.niki914.zafiro.api.screen.ShowResult
import com.niki914.zafiro.api.screen.ShowTarget
import com.niki914.zafiro.api.screen.Target
import com.niki914.zafiro.api.util.runCatchingCancellable
import com.niki914.zafiro.app.ui.viewer.InAppPreviewBridge
import com.niki914.zafiro.chat.agentic.device.AppLauncher
import com.niki914.zafiro.chat.agentic.device.UriOpener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

class PhoneDisplayScreen(
    port: DefaultDisplayPort = DefaultDisplayPort(),
    nodes: DisplayNodeTable = DisplayNodeTable(),
    private val access: PhoneScreenAccess = PhoneScreenAccess(),
    private val locked: () -> Boolean = ::isPhoneLocked,
) : A11yDisplayScreen(PhoneScreenId, ScreenKind.Phone, port, nodes) {

    private val pointer: PhonePointerPlay = PhonePointer.play

    fun info(): ScreenInfo {
        val (width, height) = port.getDisplayMetrics()
        return ScreenInfo(id, kind, width, height)
    }

    override suspend fun captureSnapshot(afterAction: Boolean): ScreenSnapshot {
        if (locked()) throw ScreenTreeUnavailable("DEVICE_LOCKED: unlock the phone to read the main screen.")
        access.prepare(PhoneScreenAccess.Need.Control)?.let { denied ->
            throw ScreenTreeUnavailable(denied.message)
        }
        return super.captureSnapshot(afterAction)
    }

    override suspend fun image(): ImageFrame {
        if (locked()) throw ScreenImageUnavailable("DEVICE_LOCKED", "Unlock the phone first.")
        access.prepare(PhoneScreenAccess.Need.Capture)?.let { denied ->
            throw ScreenImageUnavailable(denied.code, denied.message)
        }
        return super.image()
    }

    override suspend fun act(action: ScreenAction): ActResult {
        if (locked()) return ActResult.Failed("DEVICE_LOCKED", null)
        access.prepare(PhoneScreenAccess.Need.Control)?.let { denied ->
            return ActResult.Failed(denied.code, null)
        }
        return when (val cue = phoneCue(action, ::locate)) {
            is PhoneCue.Reject -> ActResult.Failed(cue.code, null)
            PhoneCue.Skip -> super.act(action)
            is PhoneCue.Arrive -> pointer.atPoint(cue.x.toFloat(), cue.y.toFloat()) {
                super.act(action)
            }
            is PhoneCue.Glide -> pointer.glide(
                cue.x1.toFloat(),
                cue.y1.toFloat(),
                cue.x2.toFloat(),
                cue.y2.toFloat(),
                cue.durationMs,
            ) {
                // Use native node scrolling first and return the settled tree for every gesture.
                super.act(action)
            }
        }
    }

    private fun locate(target: Target): Pair<Int, Int>? {
        return when (target) {
            is Target.Point -> target.x to target.y
            is Target.Node -> nodes.resolve(target.token)?.let(::centerOf)
        }
    }

    private fun centerOf(node: NodeInfo): Pair<Int, Int> {
        val bounds = node.bounds
        return (bounds.left + bounds.right) / 2 to (bounds.top + bounds.bottom) / 2
    }

    override suspend fun show(target: ShowTarget): ShowResult {
        if (locked()) return ShowResult.Failed("DEVICE_LOCKED")
        launchDenial(target)?.let { return ShowResult.Failed(it) }
        access.prepare(PhoneScreenAccess.Need.OpenApp)?.let { denied ->
            return ShowResult.Failed(denied.code)
        }
        return when (target) {
            is ShowTarget.PackageName -> {
                val sent = target.browserUrl?.let { launchBrowser(target.packageName, it) }
                    ?: AppLauncher.launch(packageName = target.packageName, appName = null)
                if (sent !is ShowResult.Shown || access.backgroundDenial() != null) return sent
                val seen = withContext(Dispatchers.IO) {
                    confirmLaunch(
                        allowed = { !locked() && launchDenial(target) == null && access.backgroundDenial() == null },
                        visible = { runCatchingCancellable { port.seesPackage(target.packageName) }.getOrDefault(false) },
                    )
                }
                if (!seen) sent else ShowResult.Shown(
                    "Target package observed on phone. For launch alone this is sufficient. Page content unverified."
                )
            }
            is ShowTarget.Uri -> UriOpener.open(target.uri)
            is ShowTarget.InAppPreview -> showInAppPreview(target.url)
        }
    }

    private fun launchBrowser(pkg: String, url: String): ShowResult = runCatchingCancellable {
        val context = applicationContext()
        val intent = browserIntent(context.packageManager, pkg, url)
            ?: return@runCatchingCancellable ShowResult.Failed("BROWSER_UNAVAILABLE")
        if (locked()) return@runCatchingCancellable ShowResult.Failed("DEVICE_LOCKED")
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        ShowResult.Shown("Browser launch requested. Verify the page on phone.")
    }.getOrElse { ShowResult.Failed("BROWSER_LAUNCH_FAILED") }

    private fun showInAppPreview(url: String): ShowResult {
        val trimmed = url.trim()
        if (trimmed.isBlank()) {
            return ShowResult.Failed("MISSING_REQUIRED_FIELD")
        }
        InAppPreviewBridge.open(trimmed)
        return ShowResult.Shown("Preview opened.")
    }
}

// Never relaunch on a timeout. A slow transition is an unverified request, not a second action.
internal suspend fun confirmLaunch(allowed: () -> Boolean, visible: () -> Boolean): Boolean {
    for (wait in listOf(0L, 45L, 80L, 130L, 180L)) {
        if (wait != 0L) delay(wait)
        if (!allowed()) return false
        if (visible()) return allowed()
    }
    return false
}

private fun isPhoneLocked(): Boolean {
    val context = applicationContext()
    return context.getSystemService(KeyguardManager::class.java).isKeyguardLocked ||
        !context.getSystemService(PowerManager::class.java).isInteractive
}
