package com.niki914.zafiro.accessibility.port

import android.graphics.Bitmap
import android.graphics.Rect as AndroidRect
import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import com.niki914.logging.Logger
import com.niki914.zafiro.api.util.runCatchingCancellable
import com.niki914.zafiro.api.util.tryOrNull
import com.niki914.zafiro.accessibility.driver.AccessibilityDriver
import com.niki914.zafiro.accessibility.driver.SystemAccessibilityDriver
import com.niki914.zafiro.accessibility.shell.ShellPointerDriver
import com.niki914.zafiro.accessibility.tree.DisplayNodeExtractor
import com.niki914.zafiro.accessibility.tree.ExtractedScreenTree
import com.niki914.zafiro.api.screen.ActionStatus
import com.niki914.zafiro.api.screen.DisplayPort
import com.niki914.zafiro.api.screen.ImageFrame
import com.niki914.zafiro.api.screen.NodeAction
import com.niki914.zafiro.api.screen.NodeInfo
import com.niki914.zafiro.api.screen.PointerAction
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
    protected val shell: ShellPointerDriver = ShellPointerDriver(),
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
        val canProbeEarly = beforeRoot != null || driver.getLastUiEventTime(displayId) >= start
        delay(if (canProbeEarly) EARLY_PROBE_MS else NO_CHANGE_PROBE_MS)
        var previousRoot: NodeInfo? = null
        var previousPackage: String? = null
        var previousTime = start
        while (uptime() < deadline) {
            val now = uptime()
            val event = driver.getLastUiEventTime(displayId)
            // Avoid walking large lists while scroll events continue.
            val wait = event + EVENT_QUIET_PERIOD_MS - SETTLE_SAMPLE_INTERVAL_MS - now
            if (wait > 0 && event >= start) {
                delay(minOf(wait, (deadline - now).coerceAtLeast(1L)))
                continue
            }
            val tree = sample(version)
            val lastEvent = driver.getLastUiEventTime(displayId)
            if (tree != null) {
                val nowChanged = beforeRoot != null &&
                    (tree.root != beforeRoot || tree.appPackage != beforePackage)
                val noChangeConfirmation = NO_CHANGE_PROBE_MS + SETTLE_SAMPLE_INTERVAL_MS
                val ready = lastEvent >= start || nowChanged || now - start >= noChangeConfirmation
                if (previousPackage == tree.appPackage && previousRoot == tree.root &&
                    ready && lastEvent <= previousTime &&
                    (lastEvent < start || uptime() - lastEvent >= EVENT_QUIET_PERIOD_MS)
                ) {
                    return publish(tree)
                }
                recycleNodes(tree.rawNodeMap.values)
                if (!nowChanged && lastEvent < start && now - start < NO_CHANGE_PROBE_MS) {
                    delay(NO_CHANGE_PROBE_MS - (now - start))
                    continue
                }
            }
            previousRoot = tree?.root
            previousPackage = tree?.appPackage
            previousTime = now
            delay(SETTLE_SAMPLE_INTERVAL_MS)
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
        val node = rawNodeCache[token.index] ?: return ActionStatus.Failed("NODE_STALE")

        val success = when (action) {
            NodeAction.Click -> {
                if (node.isClickable && driver.performNodeAction(node, AccessibilityNodeInfo.ACTION_CLICK)) {
                    true
                } else {
                    val rect = AndroidRect()
                    node.getBoundsInScreen(rect)
                    val cx = rect.centerX().toFloat()
                    val cy = rect.centerY().toFloat()
                    driver.dispatchGesture(displayId, cx, cy, cx, cy, 100L) ||
                            shell.tap(displayId, rect.centerX(), rect.centerY())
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
                    driver.dispatchGesture(displayId, cx, cy, cx, cy, 1500L) ||
                            shell.swipe(displayId, rect.centerX(), rect.centerY(), rect.centerX(), rect.centerY(), 1500L)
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
                    driver.dispatchGesture(displayId, cx, cy, cx, targetY, 300L) ||
                            shell.swipe(displayId, rect.centerX(), rect.centerY(), rect.centerX(), targetY.toInt(), 300L)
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
                    driver.dispatchGesture(displayId, cx, cy, cx, targetY, 300L) ||
                            shell.swipe(displayId, rect.centerX(), rect.centerY(), rect.centerX(), targetY.toInt(), 300L)
                }
            }
        }

        return if (success) ActionStatus.Done else ActionStatus.Failed("ACTION_FAILED")
    }

    override suspend fun inject(action: PointerAction): ActionStatus {
        val ok = when (action) {
            is PointerAction.Tap -> gestureOrShell(
                gesture = {
                    driver.dispatchGesture(
                        displayId,
                        action.x.toFloat(),
                        action.y.toFloat(),
                        action.x.toFloat(),
                        action.y.toFloat(),
                        100L,
                    )
                },
                shell = { shell.tap(displayId, action.x, action.y) },
            )
            is PointerAction.LongClick -> gestureOrShell(
                gesture = {
                    driver.dispatchGesture(
                        displayId,
                        action.x.toFloat(),
                        action.y.toFloat(),
                        action.x.toFloat(),
                        action.y.toFloat(),
                        1500L,
                    )
                },
                shell = {
                    shell.swipe(displayId, action.x, action.y, action.x, action.y, 1500L)
                },
            )
            is PointerAction.Swipe -> gestureOrShell(
                gesture = {
                    driver.dispatchGesture(
                        displayId,
                        action.x1.toFloat(),
                        action.y1.toFloat(),
                        action.x2.toFloat(),
                        action.y2.toFloat(),
                        action.durationMs,
                    )
                },
                shell = {
                    shell.swipe(displayId, action.x1, action.y1, action.x2, action.y2, action.durationMs)
                },
            )
            is PointerAction.Key -> {
                if (displayId != Display.DEFAULT_DISPLAY && action.code in GLOBAL_SYSTEM_KEYCODES) {
                    Logger.w(TAG, "Rejected global keycode ${action.code} on secondary displayId=$displayId")
                    return ActionStatus.Failed("UNSUPPORTED_GLOBAL_KEY_ON_VIRTUAL_SCREEN")
                }
                if (displayId == Display.DEFAULT_DISPLAY) {
                    // WHY: maps KeyEvent keycodes (BACK=4, HOME=3, APP_SWITCH=187, NOTIFICATION=83, QUICK_SETTINGS=84) to AccessibilityService.GLOBAL_ACTION_* ints.
                    val globalAction = when (action.code) {
                        4 -> 1
                        3 -> 2
                        187 -> 3
                        83 -> 4
                        84 -> 5
                        else -> null
                    }
                    if (globalAction != null && driver.performGlobalAction(globalAction)) {
                        return ActionStatus.Done
                    }
                }
                runCatchingCancellable {
                    shell.key(displayId, action.code)
                }.getOrElse { error ->
                    Logger.w(TAG, "shell.key failed for displayId=$displayId code=${action.code}", error)
                    false
                }
            }
        }
        return if (ok) ActionStatus.Done else ActionStatus.Failed("ACTION_FAILED")
    }

    private suspend fun gestureOrShell(
        gesture: suspend () -> Boolean,
        shell: suspend () -> Boolean,
    ): Boolean {
        if (gesture()) return true
        return shell()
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
        private const val EARLY_PROBE_MS = 100L
        private const val NO_CHANGE_PROBE_MS = 200L
        const val EVENT_QUIET_PERIOD_MS = 180L

        // WHY: AOSP routes global keys to DEFAULT_DISPLAY or whole-device hardware, so virtual displays fast-fail them to avoid disrupting the main screen.
        // WHY: HOME=3, APP_SWITCH=187, RECENT_APPS=312, NOTIFICATION=83, QUICK_SETTINGS=84, POWER=26, SLEEP=223, WAKEUP=224, SOFT_SLEEP=276, ASSIST=219, VOICE_ASSIST=231, VOLUME=24/25/164.
        val GLOBAL_SYSTEM_KEYCODES: Set<Int> = setOf(
            3,
            187,
            312,
            83,
            84,
            26,
            223,
            224,
            276,
            219,
            231,
            24,
            25,
            164,
        )
    }
}
