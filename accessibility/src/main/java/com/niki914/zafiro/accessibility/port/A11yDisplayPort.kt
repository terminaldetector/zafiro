package com.niki914.zafiro.accessibility.port

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Rect as AndroidRect
import android.os.SystemClock
import android.view.Display
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.niki914.logging.Logger
import com.niki914.zafiro.api.util.runCatchingCancellable
import com.niki914.zafiro.api.util.tryOrNull
import com.niki914.zafiro.accessibility.driver.AccessibilityDriver
import com.niki914.zafiro.accessibility.driver.SystemAccessibilityDriver
import com.niki914.zafiro.accessibility.tree.DisplayNodeExtractor
import com.niki914.zafiro.accessibility.tree.ExtractedScreenTree
import com.niki914.zafiro.api.screen.ActionStatus
import com.niki914.zafiro.api.screen.DisplayPort
import com.niki914.zafiro.api.screen.ImageFrame
import com.niki914.zafiro.api.screen.NodeAction
import com.niki914.zafiro.api.screen.NodeInfo
import com.niki914.zafiro.api.screen.PointerAction
import com.niki914.zafiro.api.screen.ScreenRestrictions
import com.niki914.zafiro.api.screen.ScreenId
import com.niki914.zafiro.api.screen.ScreenImageUnavailable
import com.niki914.zafiro.api.screen.SemanticToken
import com.niki914.zafiro.api.screen.ShowStatus
import com.niki914.zafiro.api.screen.ShowTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap

open class A11yDisplayPort(
    override val displayId: Int,
    protected val driver: AccessibilityDriver = SystemAccessibilityDriver,
) : DisplayPort {

    private val rawNodeCache = ConcurrentHashMap<Int, AccessibilityNodeInfo>()

    @Volatile
    protected var lastYamlSnapshot: String = ""

    fun getDisplayMetrics(): Pair<Int, Int> = driver.getDisplayMetrics(displayId)

    private fun recycleOldNodes() {
        val oldNodes = rawNodeCache.values.toList()
        rawNodeCache.clear()
        oldNodes.forEach { node ->
            tryOrNull {
                @Suppress("DEPRECATION")
                node.recycle()
            }
        }
    }

    override suspend fun readNodes(): List<NodeInfo> = readNodes(version = "live")

    open suspend fun readNodes(version: String): List<NodeInfo> {
        repeat(4) { attempt ->
            if (attempt > 0) delay(50L)
            sample(version)?.let { return publish(it) }
        }
        recycleOldNodes()
        lastYamlSnapshot = ""
        publishedRoot = null
        publishedPackage = null
        return emptyList()
    }

    private var publishedRoot: NodeInfo? = null
    private var publishedPackage: String? = null

    private fun publish(tree: ExtractedScreenTree): List<NodeInfo> {
        recycleOldNodes()
        rawNodeCache.putAll(tree.rawNodeMap)
        lastYamlSnapshot = tree.yaml
        publishedRoot = tree.root
        publishedPackage = tree.appPackage
        return tree.flatNodes
    }

    protected open fun sample(version: String): ExtractedScreenTree? {
        val root = driver.getActiveWindowRoot(displayId) ?: return null
        val (width, height) = driver.getDisplayMetrics(displayId)
        return DisplayNodeExtractor.extract(root, width, height, root.packageName?.toString().orEmpty(), version)
    }

    // Check the target window without extracting its text or invalidating interaction tokens.
    @Suppress("DEPRECATION")
    fun seesPackage(expected: String): Boolean {
        val root = driver.getActiveWindowRoot(displayId) ?: return false
        return try { root.packageName?.toString() == expected } finally { root.recycle() }
    }

    // Keep the interactive snapshot and its action tokens intact while a watch is sampling.
    fun observeLabels(packageName: String): List<String>? {
        val tree = sample("watch") ?: return null
        try {
            if (tree.appPackage != packageName) return null
            return tree.flatNodes.mapNotNull { node ->
                val raw = tree.rawNodeMap[node.index] ?: return@mapNotNull null
                if (node.isEditable || raw.isPassword || !raw.isVisibleToUser) return@mapNotNull null
                node.text.ifBlank { node.contentDesc }.takeIf { it.isNotBlank() }
            }
        } finally {
            recycleNodes(tree.rawNodeMap.values)
        }
    }

    // Hold only immutable nodes between probes. The last matching sample becomes the action result.
    open suspend fun readAfterAction(version: String): List<NodeInfo> {
        val start = uptime()
        val deadline = start + DEFAULT_SETTLE_TIMEOUT_MS
        val beforeRoot = publishedRoot
        val beforePackage = publishedPackage
        val confirmUnchangedAt = start + NO_CHANGE_PROBE_MS + SETTLE_SAMPLE_INTERVAL_MS
        var probeAt = start + if (beforeRoot == null) NO_CHANGE_PROBE_MS else EARLY_PROBE_MS
        var previousRoot: NodeInfo? = null
        var previousPackage: String? = null
        var previousEvent = 0L
        while (true) {
            val now = uptime()
            if (now >= deadline) break
            val event = driver.getLastUiEventTime(displayId)
            // While waiting for a delayed change, poll just the in-process event clock. A new
            // event supersedes the fallback timer, but a moving list still needs time to settle.
            // An immediate change can settle in two frames of observation. Delayed events,
            // animations and unchanged roots retain the conservative quiet period.
            val quick = beforeRoot != null && event in start..(start + EARLY_PROBE_MS) &&
                (previousRoot == null || (previousEvent == event &&
                    (previousRoot != beforeRoot || previousPackage != beforePackage)))
            val quiet = if (quick) FAST_QUIET_MS else EVENT_QUIET_PERIOD_MS
            val wait = if (event >= start) {
                event + quiet - SETTLE_SAMPLE_INTERVAL_MS - now
            } else {
                minOf(probeAt - now, SETTLE_SAMPLE_INTERVAL_MS)
            }
            if (wait > 0) {
                delay(minOf(wait, deadline - now))
                continue
            }
            val tree = sample(version)
            val lastEvent = driver.getLastUiEventTime(displayId)
            probeAt = now
            if (tree != null) {
                val changed = beforeRoot != null &&
                    (tree.appPackage != beforePackage || tree.root != beforeRoot)
                val ready = if (lastEvent >= start) {
                    uptime() - lastEvent >= (if (changed) quiet else EVENT_QUIET_PERIOD_MS)
                } else changed || now >= confirmUnchangedAt
                if (ready && previousEvent == lastEvent && event == lastEvent &&
                    previousPackage == tree.appPackage && previousRoot == tree.root
                ) {
                    return publish(tree)
                }
                recycleNodes(tree.rawNodeMap.values)
                // Keep an unchanged early tree as the first sample. Verify it at the full
                // deadline for silent changes instead of walking the same tree three times.
                if (!changed && beforeRoot != null && lastEvent < start) probeAt = confirmUnchangedAt
            }
            previousRoot = tree?.root
            previousPackage = tree?.appPackage
            previousEvent = event
            // Binder traversal can itself take most of the sample interval on large screens.
            val finished = uptime()
            val gap = (now + SETTLE_SAMPLE_INTERVAL_MS - finished).coerceAtLeast(16L)
            delay(minOf(gap, (deadline - finished).coerceAtLeast(1L)))
        }
        return readNodes(version)
    }

    private fun recycleNodes(nodes: Collection<AccessibilityNodeInfo>) {
        nodes.forEach { node ->
            tryOrNull {
                @Suppress("DEPRECATION")
                node.recycle()
            }
        }
    }

    protected open fun uptime(): Long = SystemClock.elapsedRealtime().takeIf { it > 0 } ?: System.nanoTime() / 1_000_000L

    override suspend fun frame(): ImageFrame {
        val bitmap = driver.takeScreenshot(displayId)
            ?: throw ScreenImageUnavailable("SCREENSHOT_FAILED", "Failed to capture screenshot on displayId=$displayId")

        val pngBytes = encodeBitmapToPng(bitmap)
            ?: throw ScreenImageUnavailable("CODEC_UNAVAILABLE", "Failed to encode screenshot bitmap on displayId=$displayId")

        return ImageFrame(
            screen = ScreenId(if (displayId == Display.DEFAULT_DISPLAY) "phone" else "vd-$displayId"),
            width = bitmap.width,
            height = bitmap.height,
            png = pngBytes,
        )
    }

    override suspend fun perform(
        token: SemanticToken,
        action: NodeAction,
        text: String?,
    ): ActionStatus {
        ScreenRestrictions.denied(publishedPackage, input = true)?.let { reason ->
            if (publishedPackage != null) return ActionStatus.Failed(reason)
        }
        val node = rawNodeCache[token.index] ?: return ActionStatus.Failed("NODE_STALE")

        ScreenRestrictions.denied(node.packageName?.toString(), input = true)?.let { return ActionStatus.Failed(it) }
        val success = when (action) {
            NodeAction.Click -> {
                if (node.isClickable && driver.performNodeAction(node, AccessibilityNodeInfo.ACTION_CLICK)) {
                    true
                } else {
                    val rect = AndroidRect()
                    node.getBoundsInScreen(rect)
                    val cx = rect.centerX().toFloat()
                    val cy = rect.centerY().toFloat()
                    driver.dispatchGesture(displayId, cx, cy, cx, cy, TAP_DURATION_MS)
                }
            }
            NodeAction.LongClick -> {
                if (node.isLongClickable && driver.performNodeAction(node, AccessibilityNodeInfo.ACTION_LONG_CLICK)) {
                    true
                } else {
                    val rect = AndroidRect()
                    node.getBoundsInScreen(rect)
                    val cx = rect.centerX().toFloat()
                    val cy = rect.centerY().toFloat()
                    driver.dispatchGesture(displayId, cx, cy, cx, cy, 1500L)
                }
            }
            NodeAction.SetText -> {
                driver.performNodeAction(node, AccessibilityNodeInfo.ACTION_SET_TEXT, text)
            }
            NodeAction.ScrollForward -> {
                if (driver.performNodeAction(node, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) {
                    true
                } else {
                    val rect = AndroidRect()
                    node.getBoundsInScreen(rect)
                    val cx = rect.centerX().toFloat()
                    val cy = rect.centerY().toFloat()
                    val targetY = (cy - 200).coerceAtLeast(0f)
                    driver.dispatchGesture(displayId, cx, cy, cx, targetY, 200L)
                }
            }
            NodeAction.ScrollBackward -> {
                if (driver.performNodeAction(node, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) {
                    true
                } else {
                    val rect = AndroidRect()
                    node.getBoundsInScreen(rect)
                    val cx = rect.centerX().toFloat()
                    val cy = rect.centerY().toFloat()
                    val targetY = cy + 200
                    driver.dispatchGesture(displayId, cx, cy, cx, targetY, 200L)
                }
            }
        }

        return if (success) ActionStatus.Done else ActionStatus.Failed("ACTION_FAILED")
    }

    override suspend fun inject(action: PointerAction): ActionStatus {
        val ok = when (action) {
            is PointerAction.Tap -> driver.dispatchGesture(
                displayId, action.x.toFloat(), action.y.toFloat(), action.x.toFloat(), action.y.toFloat(), TAP_DURATION_MS,
            )
            is PointerAction.LongClick -> driver.dispatchGesture(
                displayId, action.x.toFloat(), action.y.toFloat(), action.x.toFloat(), action.y.toFloat(), 1500L,
            )
            is PointerAction.Swipe -> driver.dispatchGesture(
                displayId, action.x1.toFloat(), action.y1.toFloat(),
                action.x2.toFloat(), action.y2.toFloat(), action.durationMs,
            )
            is PointerAction.Key -> {
                // WHY: AccessibilityService global actions (including Back) have no display selector.
                if (displayId != Display.DEFAULT_DISPLAY) {
                    return ActionStatus.Failed("UNSUPPORTED_GLOBAL_KEY_ON_VIRTUAL_SCREEN")
                }
                val globalAction = when (action.code) {
                    KeyEvent.KEYCODE_BACK -> AccessibilityService.GLOBAL_ACTION_BACK
                    KeyEvent.KEYCODE_HOME -> AccessibilityService.GLOBAL_ACTION_HOME
                    KeyEvent.KEYCODE_APP_SWITCH -> AccessibilityService.GLOBAL_ACTION_RECENTS
                    KeyEvent.KEYCODE_NOTIFICATION -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
                    // Legacy screen_operation shortcut for the quick settings panel.
                    84 -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
                    else -> return ActionStatus.Failed("UNSUPPORTED_KEY")
                }
                driver.performGlobalAction(globalAction)
            }
        }
        return if (ok) ActionStatus.Done else ActionStatus.Failed("ACTION_FAILED")
    }

    override suspend fun show(target: ShowTarget): ShowStatus {
        // WHY: app launching requires Intent/ActivityOptions at the Screen facade, not the raw DisplayPort.
        return ShowStatus.Failed("NOT_SUPPORTED_ON_PORT")
    }

    fun latestYaml(): String = lastYamlSnapshot

    private suspend fun encodeBitmapToPng(bitmap: Bitmap): ByteArray? = withContext(Dispatchers.Default) {
        runCatchingCancellable {
            val software = bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return@runCatchingCancellable null
            try {
                ByteArrayOutputStream().use { out ->
                    if (!software.compress(Bitmap.CompressFormat.PNG, 100, out)) return@runCatchingCancellable null
                    out.toByteArray()
                }
            } finally {
                software.recycle()
                bitmap.recycle()
            }
        }.onFailure { error ->
            Logger.w(TAG, "encodeBitmapToPng failed: ${error.message}")
        }.getOrNull()
    }

    companion object {
        private const val TAG = "niki914_zafiro_A11yDisplayPort"
        const val DEFAULT_SETTLE_TIMEOUT_MS = 2_000L
        const val SETTLE_SAMPLE_INTERVAL_MS = 50L
        private const val TAP_DURATION_MS = 50L
        private const val EARLY_PROBE_MS = 32L
        private const val NO_CHANGE_PROBE_MS = 200L
        private const val FAST_QUIET_MS = 96L
        const val EVENT_QUIET_PERIOD_MS = 140L
    }
}
