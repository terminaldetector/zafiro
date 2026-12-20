package com.niki914.zafiro.app.screen

import com.niki914.logging.Logger
import android.os.Build
import com.niki914.zafiro.api.screen.CloseResult
import com.niki914.zafiro.api.screen.OpenKind
import com.niki914.zafiro.api.screen.OpenResult
import com.niki914.zafiro.api.screen.PhoneScreenId
import com.niki914.zafiro.api.screen.Screen
import com.niki914.zafiro.api.screen.ScreenAction
import com.niki914.zafiro.api.screen.ScreenId
import com.niki914.zafiro.api.screen.ScreenInfo
import com.niki914.zafiro.api.screen.Screens
import com.niki914.zafiro.api.screen.ShowResult
import com.niki914.zafiro.api.screen.ShowTarget
import com.niki914.zafiro.api.screen.VirtualDisplayContext
import com.niki914.zafiro.api.screen.VirtualDisplayOrientation
import com.niki914.zafiro.api.telemetry.Metrics
import com.niki914.zafiro.api.util.runCatchingCancellable
import com.niki914.zafiro.app.R
import com.niki914.zafiro.app.ui.helper.ZafiroToast
import com.niki914.zafiro.business.permission.Permission
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

internal data class ForegroundVirtualDisplayState(
    val screenId: ScreenId,
    val stage: StateFlow<VirtualDisplayStage>,
    val isOverlayShowing: Boolean,
    val windowCount: Int,
    val windowNumber: Int,
)

internal const val PRIVATE_GAME_DISPLAY_OWNER_PREFIX = "game-session:"

object AppScreens : Screens {
    private const val TAG = "niki914_zafiro_AppScreens"

    private val sessions = ScreenSessions()
    private val access = PhoneScreenAccess()
    private val phone = PhoneDisplayScreen(access = access)
    private val gate = Mutex()
    private val cardScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val virtualScreens = ConcurrentHashMap<ScreenId, VirtualDisplayScreen>()
    private val conversationScreens = ConcurrentHashMap<String, ScreenId>()
    @Volatile
    private var foregroundConversationId: String? = null
    private val overlayVisibleConversations = ConcurrentHashMap.newKeySet<String>()
    @Volatile
    private var activeOverlayScreenId: ScreenId? = null

    private val _foregroundState = MutableStateFlow<ForegroundVirtualDisplayState?>(null)
    internal val foregroundState: StateFlow<ForegroundVirtualDisplayState?> = _foregroundState.asStateFlow()

    private val vdController by lazy {
        NativeDisplayController(applicationContext())
    }

    private fun bindingKey(conversationId: String?): String? {
        return conversationId?.takeIf { it.isNotBlank() }
    }

    private fun VirtualDisplayScreen.isGameDisplay(): Boolean =
        ownerConversationId?.startsWith(PRIVATE_GAME_DISPLAY_OWNER_PREFIX) == true

    private fun VirtualDisplayScreen.canAccess(conversationId: String?): Boolean {
        val owner = ownerConversationId
        return when {
            isGameDisplay() -> owner == conversationId
            owner == null || conversationId == null -> true
            else -> owner == conversationId
        }
    }

    private fun windows(key: String?) = virtualScreens.values
        .filter { key != null && it.ownerConversationId == key }.sortedBy { it.port.displayId }

    override fun beginTurn(conversationId: String, backgroundOnly: Boolean) = sessions.begin(conversationId, backgroundOnly)

    override fun endTurn(conversationId: String) = sessions.end(conversationId)

    override fun backgroundOnly(conversationId: String) = sessions.backgroundOnly(conversationId)

    private suspend fun prepareWindow(owner: String): PhoneScreenDenial? =
        if (sessions.backgroundOnly(owner)) access.backgroundDenial()
        else access.prepare(PhoneScreenAccess.Need.VirtualDisplay)

    override suspend fun openWindow(owner: String, orientation: VirtualDisplayOrientation): OpenResult {
        if (owner.isBlank() || owner.startsWith(PRIVATE_GAME_DISPLAY_OWNER_PREFIX)) {
            return OpenResult.Rejected("NO_CONVERSATION")
        }
        prepareWindow(owner)?.let { return OpenResult.Rejected(it.code) }
        return gate.withLock {
            openVirtualLocked(owner, orientation, additional = true)
        }
    }

    override suspend fun nextWindow(owner: String) {
        gate.withLock {
            if (foregroundConversationId != owner) return@withLock
            val all = windows(owner)
            if (all.size < 2) return@withLock
            val current = all.indexOfFirst { it.id == conversationScreens[owner] }
            val next = all[(current + 1) % all.size]
            selectLocked(owner, next)
        }
    }

    internal suspend fun selectWindow(owner: String, id: ScreenId) {
        gate.withLock {
            if (foregroundConversationId != owner) return@withLock
            val window = virtualScreens[id]?.takeIf { it.ownerConversationId == owner } ?: return@withLock
            selectLocked(owner, window)
        }
    }

    private suspend fun selectLocked(owner: String, next: VirtualDisplayScreen) {
        conversationScreens[owner] = next.id
        if (owner in overlayVisibleConversations) {
            windows(owner).forEach { it.setPaused(it.id != next.id) }
            bindOverlay(next)
        }
        refreshForegroundState()
    }

    private fun refreshForegroundState() {
        val key = bindingKey(foregroundConversationId)
        val screenId = key?.let { conversationScreens[it] }
        val screen = screenId?.let { virtualScreens[it] }
        _foregroundState.value = screen?.let {
            val all = windows(key)
            ForegroundVirtualDisplayState(
                windowCount = all.size,
                windowNumber = all.indexOf(it) + 1,
                screenId = it.id,
                stage = it.stage,
                isOverlayShowing = activeOverlayScreenId == it.id && VirtualDisplayCard.isShowing,
            )
        }
    }

    override fun list(callerConversationId: String?): List<ScreenInfo> {
        val available = if (callerConversationId == null) {
            virtualScreens.values.filterNot { it.isGameDisplay() }
        } else windows(callerConversationId)
        val owned = available.map { it.info() }
        return if (!sessions.available(callerConversationId)) owned else listOf(phone.info()) + owned
    }

    override fun windowHints(owner: String) = windows(owner).associate { window ->
        val stage = window.stage.value
        val pkg = window.currentContext().packageName
        val hint = when {
            stage is VirtualDisplayStage.Launching -> "launching"
            pkg == null -> "empty"
            pkg == applicationContext().packageName && window.hasBrowser -> "webview"
            else -> "last_package=$pkg"
        }
        window.id to hint
    }

    override fun windowCapabilities(): String {
        val context = applicationContext()
        val native = Build.VERSION.SDK_INT >= 30 && context.packageManager.hasSystemFeature(
            android.content.pm.PackageManager.FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS,
        )
        val room = if (Build.VERSION.SDK_INT >= 30) windowBudget(context, virtualScreens.size) else 0
        return "windows: android_api=${Build.VERSION.SDK_INT} secondary_activities=$native " +
            "free_estimate=$room (per-app permission and launch verification required)"
    }

    override fun get(id: ScreenId, callerConversationId: String?): Screen? {
        if (id == PhoneScreenId) return phone.takeIf { sessions.acquire(callerConversationId) }
        val screen = virtualScreens[id] ?: return null
        if (!screen.canAccess(callerConversationId)) {
            return null
        }
        return screen
    }

    override suspend fun open(
        kind: OpenKind,
        ownerConversationId: String?,
        orientation: VirtualDisplayOrientation,
    ): OpenResult {
        if (kind == OpenKind.Browser) {
            val owner = ownerConversationId ?: return OpenResult.Rejected("NO_CONVERSATION")
            return openWindow(owner, orientation)
        }
        val key = bindingKey(ownerConversationId) ?: return OpenResult.Rejected("NO_CONVERSATION")
        gate.withLock {
            val existingId = conversationScreens[key]
            val existing = existingId?.let { virtualScreens[it] }
            if (existing != null) {
                if (key == bindingKey(foregroundConversationId)) {
                    refreshForegroundState()
                }
                return OpenResult.Opened(existing.info())
            }
        }
        // WHY: permission approval and accessibility binding can suspend; keep outside gate mutex so conversation switches are not blocked.
        prepareWindow(key)?.let { denied ->
            return OpenResult.Rejected(denied.code)
        }
        return gate.withLock { openVirtualLocked(key, orientation) }
    }

    override suspend fun close(id: ScreenId, callerConversationId: String?): CloseResult {
        if (id == PhoneScreenId) return CloseResult.Rejected("PHONE_NOT_CLOSABLE")
        return gate.withLock {
            val screen = virtualScreens[id] ?: return@withLock CloseResult.Rejected("UNKNOWN_SCREEN")
            if (!screen.canAccess(callerConversationId)) {
                return@withLock CloseResult.Rejected("PERMISSION_DENIED")
            }
            dismiss(screen)
            CloseResult.Closed
        }
    }

    override suspend fun closeForConversation(conversationId: String): CloseResult {
        val key = bindingKey(conversationId) ?: return CloseResult.Rejected("UNKNOWN_SCREEN")
        return gate.withLock {
            val screenId = conversationScreens[key] ?: return@withLock CloseResult.Rejected("UNKNOWN_SCREEN")
            val screen = virtualScreens[screenId] ?: return@withLock CloseResult.Rejected("UNKNOWN_SCREEN")
            dismiss(screen)
            CloseResult.Closed
        }
    }

    override fun launchApp(id: ScreenId, packageName: String) {
        val normalized = packageName.trim()
        if (normalized.isEmpty()) return
        val screen = virtualScreens[id] ?: return
        if (screen.isGameDisplay()) return
        cardScope.launch {
            runCatchingCancellable {
                when (val result = screen.show(ShowTarget.PackageName(normalized))) {
                    is ShowResult.Shown -> Unit
                    is ShowResult.Failed -> {
                        Logger.w(TAG, "launchApp failed screenId=${id.value} pkg=$normalized code=${result.code}")
                        val toastRes = if (result.code == "IN_USE_ON_MAIN") {
                            R.string.ui_virtual_display_app_in_use_on_main
                        } else {
                            R.string.ui_virtual_display_app_launch_failed
                        }
                        ZafiroToast.show(toastRes)
                    }
                    is ShowResult.Unsupported,
                    is ShowResult.Ambiguous -> {
                        Logger.w(TAG, "launchApp rejected screenId=${id.value} pkg=$normalized result=$result")
                        ZafiroToast.show(R.string.ui_virtual_display_app_launch_failed)
                    }
                }
            }.onFailure { error ->
                Logger.w(TAG, "launchApp failed screenId=${id.value} pkg=$normalized: ${error.message}")
                ZafiroToast.show(R.string.ui_virtual_display_app_launch_failed)
            }
        }
    }

    override fun hasVirtualScreen(conversationId: String?): Boolean {
        val key = bindingKey(conversationId) ?: return false
        val screenId = conversationScreens[key] ?: return false
        return virtualScreens.containsKey(screenId)
    }

    override fun virtualDisplayContext(conversationId: String?): VirtualDisplayContext? {
        val key = bindingKey(conversationId) ?: return null
        val screenId = conversationScreens[key] ?: return null
        return virtualScreens[screenId]?.currentContext()
    }

    override fun isOverlayShowing(conversationId: String?): Boolean {
        val key = bindingKey(conversationId) ?: return false
        val screenId = conversationScreens[key] ?: return false
        return activeOverlayScreenId == screenId && VirtualDisplayCard.isShowing
    }

    override fun reopenOverlay(conversationId: String?): Boolean {
        val key = bindingKey(conversationId) ?: return false
        val screenId = conversationScreens[key] ?: return false
        if (!virtualScreens.containsKey(screenId)) return false
        cardScope.launch {
            if (!permissionGranted(Permission.OVERLAY)) return@launch
            gate.withLock {
                if (bindingKey(foregroundConversationId) != key) return@withLock
                if (conversationScreens[key] != screenId) return@withLock
                val currentScreen = virtualScreens[screenId] ?: return@withLock
                overlayVisibleConversations.add(key)
                bindOverlay(currentScreen)
                // WHY: AppPicker has no preview frames, so expand the overlay immediately on reopen.
                if (currentScreen.stage.value is VirtualDisplayStage.AppPicker) {
                    VirtualDisplayCard.expandIfShowing()
                }
                refreshForegroundState()
            }
        }
        return true
    }

    override fun expandOverlay(conversationId: String?): Boolean {
        val key = bindingKey(conversationId) ?: return false
        val screenId = conversationScreens[key] ?: return false
        if (activeOverlayScreenId != screenId || !VirtualDisplayCard.isShowing) return false
        cardScope.launch {
            gate.withLock {
                if (activeOverlayScreenId == screenId && VirtualDisplayCard.isShowing) {
                    VirtualDisplayCard.expandIfShowing()
                }
            }
        }
        return true
    }

    override fun bindForegroundConversation(conversationId: String?) {
        cardScope.launch {
            gate.withLock {
                foregroundConversationId = conversationId
                val key = bindingKey(conversationId)
                val targetScreenId = key?.let { conversationScreens[it] }
                val targetScreen = targetScreenId?.let { virtualScreens[it] }

                val shouldShowOverlay = key != null && targetScreen != null &&
                    overlayVisibleConversations.contains(key) &&
                    (!sessions.backgroundOnly(key) || (activeOverlayScreenId == targetScreen.id && VirtualDisplayCard.isShowing))
                virtualScreens.values.forEach { s ->
                    s.setPaused(!(shouldShowOverlay && s.id == targetScreenId))
                }

                if (shouldShowOverlay) {
                    bindOverlay(targetScreen)
                } else {
                    activeOverlayScreenId = null
                    VirtualDisplayCard.hide()
                }
                refreshForegroundState()
            }
        }
    }

    override suspend fun transferVirtualScreen(
        fromConversationId: String,
        toConversationId: String,
    ) {
        val fromKey = bindingKey(fromConversationId) ?: return
        val toKey = bindingKey(toConversationId) ?: return
        if (fromKey == toKey) return
        gate.withLock {
            val screenId = conversationScreens[fromKey] ?: return@withLock
            if (conversationScreens.containsKey(toKey)) return@withLock
            if (virtualScreens[screenId] == null) return@withLock
            conversationScreens.remove(fromKey, screenId)
            conversationScreens[toKey] = screenId
            windows(fromKey).forEach { it.ownerConversationId = toKey }
            if (overlayVisibleConversations.remove(fromKey)) {
                overlayVisibleConversations.add(toKey)
            }
            if (toKey == bindingKey(foregroundConversationId)) {
                refreshForegroundState()
            }
        }
    }

    override fun onConversationDestroyed(conversationId: String) {
        // Only the task's termination may release its physical-screen restriction.
        cardScope.launch {
            gate.withLock {
                windows(conversationId).forEach { dismiss(it) }
            }
        }
    }

    fun restoreCard() {
        val key = bindingKey(foregroundConversationId) ?: return
        val targetScreenId = conversationScreens[key] ?: return
        val screen = virtualScreens[targetScreenId] ?: return
        if (VirtualDisplayCard.isShowing) return
        cardScope.launch {
            gate.withLock {
                // Recheck ownership after waiting for the lock: a different chat may now be active.
                if (!VirtualDisplayCard.isShowing && virtualScreens[targetScreenId] === screen &&
                    sessions.mayRestore(key, foregroundConversationId, conversationScreens[key],
                        targetScreenId, overlayVisibleConversations.contains(key))
                ) {
                    bindOverlay(screen)
                    refreshForegroundState()
                }
            }
        }
    }

    private suspend fun bindOverlay(screen: VirtualDisplayScreen) {
        activeOverlayScreenId = screen.id
        screen.setPaused(false)
        val binding = OverlayBinding(
            screenId = screen.id.value,
            frames = screen.preview(),
            stage = screen.stage,
            vdWidth = screen.width,
            vdHeight = screen.height,
            onClose = {
                bindingKey(screen.ownerConversationId)?.let { overlayVisibleConversations.remove(it) }
                screen.setPaused(true)
                cardScope.launch {
                    gate.withLock {
                        if (activeOverlayScreenId == screen.id) {
                            activeOverlayScreenId = null
                            VirtualDisplayCard.hide()
                        }
                        refreshForegroundState()
                    }
                }
            },
            onNextWindow = { screen.ownerConversationId?.let { owner -> cardScope.launch { nextWindow(owner) } } },
            onTerminate = { cardScope.launch { close(screen.id, screen.ownerConversationId) } },
            onPreviewPaused = { paused -> screen.setPaused(paused) },
            onNavKey = { keyCode ->
                cardScope.launch {
                    runCatchingCancellable {
                        screen.act(ScreenAction.Key(keyCode))
                    }.onFailure { error ->
                        Logger.e(TAG, "onNavKey failed keyCode=$keyCode", error)
                    }
                }
            },
            onEnterAppPicker = {
                screen.enterAppPicker()
            },
            onReturnFromAppPicker = {
                screen.returnFromAppPicker()
            },
            onQualityChanged = { highQuality ->
                screen.setHighQuality(highQuality)
            },
            onTouch = { event ->
                screen.injectTouch(event)
            },
            onLaunchApp = { packageName ->
                cardScope.launch {
                    runCatchingCancellable {
                        screen.show(ShowTarget.PackageName(packageName))
                    }.onFailure { error ->
                        Logger.e(TAG, "onLaunchApp failed packageName=$packageName", error)
                    }
                }
            },
        )
        if (!VirtualDisplayCard.bind(binding)) {
            activeOverlayScreenId = null
            screen.setPaused(true)
        }
    }

    private suspend fun openVirtualLocked(
        key: String,
        orientation: VirtualDisplayOrientation,
        additional: Boolean = false,
    ): OpenResult {
        val existingId = conversationScreens[key]
        val existing = existingId?.let { virtualScreens[it] }
        if (!additional && existing != null) {
            if (key == bindingKey(foregroundConversationId)) {
                refreshForegroundState()
            }
            return OpenResult.Opened(existing.info())
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return OpenResult.Rejected("WINDOW_REQUIRES_ANDROID_11")
        return runCatchingCancellable {
            val (width, height, dpi) = virtualDisplaySize(applicationContext(), orientation)
            if (windowBudget(applicationContext(), virtualScreens.size) == 0) {
                return@runCatchingCancellable OpenResult.Rejected("WINDOW_LIMIT")
            }
            val frames = VirtualDisplayFrames.open(vdController, width, height, dpi)
            if (frames == null) {
                if (virtualScreens.isEmpty()) vdController.close()
                return@runCatchingCancellable OpenResult.Rejected("DISPLAY_FAILED")
            }
            val screen = VirtualDisplayScreen(
                frames = frames,
                controller = vdController,
                access = access,
                ownerConversationId = key,
                backgroundOnly = sessions::backgroundOnly,
            )
            virtualScreens[screen.id] = screen
            conversationScreens.putIfAbsent(key, screen.id)
            // The surface drains in the background. Preview begins only when the user opens the card.
            refreshForegroundState()
            Metrics.screenOpen("virtual_display")

            OpenResult.Opened(screen.info())
        }.getOrElse { error ->
            Logger.e(TAG, "openVirtual failed unexpectedly", error)
            if (virtualScreens.isEmpty()) {
                runCatchingCancellable { vdController.close() }
            }
            OpenResult.Rejected("UNKNOWN_ERROR")
        }
    }

    private suspend fun dismiss(screen: VirtualDisplayScreen) {
        if (virtualScreens.remove(screen.id) == null) return
        bindingKey(screen.ownerConversationId)?.let { key ->
            if (conversationScreens.remove(key, screen.id)) {
                overlayVisibleConversations.remove(key)
                windows(key).firstOrNull()?.let { conversationScreens[key] = it.id }
            }
        }
        if (activeOverlayScreenId == screen.id) {
            activeOverlayScreenId = null
            runCatchingCancellable { VirtualDisplayCard.hide() }
        }
        runCatchingCancellable { screen.closeBrowser() }
        runCatchingCancellable { vdController.release(screen.port.displayId) }
        runCatchingCancellable { screen.closeLocal() }
        if (virtualScreens.isEmpty()) {
            runCatchingCancellable { vdController.close() }
        }
        refreshForegroundState()
    }
}
