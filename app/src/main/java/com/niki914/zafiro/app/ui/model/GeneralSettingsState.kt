package com.niki914.zafiro.app.ui.model

import com.niki914.logging.Logger
import com.niki914.uikit.base.ComposeMVIViewModel
import com.niki914.zafiro.business.permission.Permission
import com.niki914.zafiro.business.permission.PermissionManager
import com.niki914.zafiro.business.permission.PermissionState
import com.niki914.zafiro.repo.XRepo
import com.niki914.zafiro.service.requireService

data class ExclusionApp(val pkg: String, val title: String)

data class GeneralSettingsUiState(
    val showExclusions: Boolean = false,
    val blockedApps: Set<String> = com.niki914.zafiro.api.screen.ScreenRestrictions.blocked(),
    val packages: List<ExclusionApp> = emptyList(),
    val residentNotificationEnabled: Boolean = false,
    val turnNotificationEnabled: Boolean = false,
    val loadLastConversation: Boolean = true,
    val alwaysShowMessageActions: Boolean = true,
    val alwaysShowDetailedToolOutput: Boolean = false,
    val voiceAssistantIsolatedSession: Boolean = false,
    val isLoading: Boolean = false,
)

sealed interface GeneralSettingsIntent {
    data object Load : GeneralSettingsIntent
    data object OpenExclusions : GeneralSettingsIntent
    data object CloseExclusions : GeneralSettingsIntent
    data class Block(val pkg: String, val blocked: Boolean) : GeneralSettingsIntent
    data class ToggleResidentNotification(val enabled: Boolean) : GeneralSettingsIntent
    data class ToggleTurnNotification(val enabled: Boolean) : GeneralSettingsIntent
    data class ToggleLoadLastConversation(val enabled: Boolean) : GeneralSettingsIntent
    data class ToggleAlwaysShowMessageActions(val enabled: Boolean) : GeneralSettingsIntent
    data class ToggleAlwaysShowDetailedToolOutput(val enabled: Boolean) : GeneralSettingsIntent
    data class ToggleVoiceAssistantIsolatedSession(val enabled: Boolean) : GeneralSettingsIntent
}

class GeneralSettingsViewModel :
    ComposeMVIViewModel<GeneralSettingsIntent, GeneralSettingsUiState, Nothing>() {

    override fun initUiState(): GeneralSettingsUiState = GeneralSettingsUiState()

    override suspend fun handleIntent(intent: GeneralSettingsIntent) {
        when (intent) {
            GeneralSettingsIntent.Load -> loadSettings()
            GeneralSettingsIntent.OpenExclusions -> {
                val blocked = com.niki914.zafiro.api.screen.ScreenRestrictions.blocked()
                updateState { copy(showExclusions = true, blockedApps = blocked) }
                val apps = com.niki914.zafiro.api.util.runCatchingCancellable {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        com.niki914.zafiro.chat.agentic.device.AppInfoProvider.cache().listAll()
                            .map { ExclusionApp(it.packageName, it.appName) }
                    }
                }.getOrDefault(emptyList())
                val rows = (apps + blocked.map { ExclusionApp(it, it) }).distinctBy { it.pkg }
                    .sortedWith(compareByDescending<ExclusionApp> { it.pkg in blocked }.thenBy { it.title.lowercase() })
                updateState { copy(packages = rows) }
            }
            GeneralSettingsIntent.CloseExclusions -> updateState { copy(showExclusions = false) }
            is GeneralSettingsIntent.Block -> {
                if (!currentState.showExclusions || currentState.packages.none { it.pkg == intent.pkg }) return
                val next = if (intent.blocked) currentState.blockedApps + intent.pkg
                    else currentState.blockedApps - intent.pkg
                com.niki914.zafiro.app.screen.saveExclusions(next)
                updateState { copy(blockedApps = next) }
            }
            is GeneralSettingsIntent.ToggleResidentNotification -> toggleResidentNotification(intent.enabled)
            is GeneralSettingsIntent.ToggleTurnNotification -> toggleTurnNotification(intent.enabled)
            is GeneralSettingsIntent.ToggleLoadLastConversation -> toggleLoadLastConversation(intent.enabled)
            is GeneralSettingsIntent.ToggleAlwaysShowMessageActions -> toggleAlwaysShowMessageActions(
                intent.enabled
            )

            is GeneralSettingsIntent.ToggleAlwaysShowDetailedToolOutput ->
                toggleAlwaysShowDetailedToolOutput(intent.enabled)

            is GeneralSettingsIntent.ToggleVoiceAssistantIsolatedSession ->
                toggleVoiceAssistantIsolatedSession(intent.enabled)
        }
    }

    private suspend fun loadSettings() {
        updateState { copy(isLoading = true) }
        runCatching {
            val loadLastConversation = XRepo.loadLastConversationOnStartup()
            val alwaysShowMessageActions = XRepo.alwaysShowMessageActions()
            val alwaysShowDetailedToolOutput = XRepo.alwaysShowDetailedToolOutput()
            val voiceAssistantIsolatedSession = XRepo.voiceAssistantIsolatedSession()
            val residentNotificationEnabled = XRepo.residentNotificationEnabled()
            val turnNotificationEnabled = XRepo.turnNotificationEnabled()
            updateState {
                copy(
                    loadLastConversation = loadLastConversation,
                    alwaysShowMessageActions = alwaysShowMessageActions,
                    alwaysShowDetailedToolOutput = alwaysShowDetailedToolOutput,
                    voiceAssistantIsolatedSession = voiceAssistantIsolatedSession,
                    residentNotificationEnabled = residentNotificationEnabled,
                    turnNotificationEnabled = turnNotificationEnabled,
                    isLoading = false,
                )
            }
        }.onFailure {
            Logger.w(TAG, "load failed ${it.message}")
            updateState { copy(isLoading = false) }
        }
    }

    // WHY: PermissionManager suspends using ApplicationService's Activity, so permission requests stay in the VM instead of UI effects.
    private suspend fun ensurePermission(permission: Permission): Boolean {
        val pm = requireService<PermissionManager>()
        return pm.status(permission) == PermissionState.GRANTED ||
                pm.request(permission).finalState == PermissionState.GRANTED
    }

    private suspend fun toggleResidentNotification(enabled: Boolean) {
        if (!enabled) {
            updateState { copy(residentNotificationEnabled = false) }
            XRepo.setResidentNotificationEnabled(false)
            return
        }
        if (!ensurePermission(Permission.NOTIFICATION)) return
        updateState { copy(residentNotificationEnabled = true) }
        XRepo.setResidentNotificationEnabled(true)
    }

    private suspend fun toggleTurnNotification(enabled: Boolean) {
        if (!enabled) {
            updateState { copy(turnNotificationEnabled = false) }
            XRepo.setTurnNotificationEnabled(false)
            return
        }
        if (!ensurePermission(Permission.NOTIFICATION)) return
        updateState { copy(turnNotificationEnabled = true) }
        XRepo.setTurnNotificationEnabled(true)
    }

    private suspend fun toggleLoadLastConversation(enabled: Boolean) {
        updateState { copy(loadLastConversation = enabled) }
        try {
            XRepo.setLoadLastConversationOnStartup(enabled)
        } catch (e: Throwable) {
            e.printStackTrace()
            throw e
        }
    }

    private suspend fun toggleAlwaysShowMessageActions(enabled: Boolean) {
        updateState { copy(alwaysShowMessageActions = enabled) }
        try {
            XRepo.setAlwaysShowMessageActions(enabled)
        } catch (e: Throwable) {
            e.printStackTrace()
            throw e
        }
    }

    private suspend fun toggleAlwaysShowDetailedToolOutput(enabled: Boolean) {
        updateState { copy(alwaysShowDetailedToolOutput = enabled) }
        XRepo.setAlwaysShowDetailedToolOutput(enabled)
    }

    private suspend fun toggleVoiceAssistantIsolatedSession(enabled: Boolean) {
        updateState { copy(voiceAssistantIsolatedSession = enabled) }
        try {
            XRepo.setVoiceAssistantIsolatedSession(enabled)
        } catch (e: Throwable) {
            e.printStackTrace()
            throw e
        }
    }

    private companion object {
        private const val TAG = "niki914_zafiro_GeneralSettingsViewModel"
    }
}
