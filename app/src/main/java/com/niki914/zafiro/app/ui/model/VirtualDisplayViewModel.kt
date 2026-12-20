package com.niki914.zafiro.app.ui.model

import androidx.lifecycle.viewModelScope
import com.niki914.logging.Logger
import com.niki914.uikit.base.ComposeMVIViewModel
import com.niki914.zafiro.api.screen.OpenResult
import com.niki914.zafiro.api.screen.ScreenKind
import com.niki914.zafiro.api.screen.Screens
import com.niki914.zafiro.api.screen.ShowResult
import com.niki914.zafiro.api.screen.ShowTarget
import com.niki914.zafiro.api.screen.VirtualDisplayOrientation
import com.niki914.zafiro.app.screen.AppScreens
import com.niki914.zafiro.app.screen.RecentVirtualDisplayAppsStore
import com.niki914.zafiro.app.screen.VirtualDisplayAppItem
import com.niki914.zafiro.app.screen.loadVirtualDisplayAppItems
import com.niki914.zafiro.app.screen.resolveRecentAppItems
import com.niki914.zafiro.repo.XRepo
import com.niki914.zafiro.service.findService
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class VirtualDisplayUiState(
    val isLoadingApps: Boolean = true,
    val creatingPackageName: String? = null,
    val recentApps: List<VirtualDisplayAppItem> = emptyList(),
    val allApps: List<VirtualDisplayAppItem> = emptyList(),
) {
    val isCreating: Boolean get() = creatingPackageName != null
}

internal sealed interface VirtualDisplayIntent {
    data class CreateAndLaunch(
        val conversationId: String,
        val packageName: String,
    ) : VirtualDisplayIntent
}

internal sealed interface VirtualDisplayEffect {
    data object CreatedAndClose : VirtualDisplayEffect
    data class Failed(val code: String) : VirtualDisplayEffect
}

internal class VirtualDisplayViewModel :
    ComposeMVIViewModel<VirtualDisplayIntent, VirtualDisplayUiState, VirtualDisplayEffect>() {

    init {
        viewModelScope.launch {
            RecentVirtualDisplayAppsStore.ensureLoaded()
            val allApps = loadVirtualDisplayAppItems()
            val recent = resolveRecentAppItems(
                RecentVirtualDisplayAppsStore.recentPackages.value,
                allApps,
            )
            updateState {
                copy(
                    isLoadingApps = false,
                    allApps = allApps,
                    recentApps = recent,
                )
            }
        }
        viewModelScope.launch {
            RecentVirtualDisplayAppsStore.recentPackages.collect { recentPackages ->
                val currentAll = currentState.allApps
                if (currentAll.isNotEmpty()) {
                    updateState {
                        copy(recentApps = resolveRecentAppItems(recentPackages, currentAll))
                    }
                }
            }
        }
    }

    override fun initUiState(): VirtualDisplayUiState = VirtualDisplayUiState()

    override suspend fun handleIntent(intent: VirtualDisplayIntent) {
        when (intent) {
            is VirtualDisplayIntent.CreateAndLaunch -> createAndLaunch(
                conversationId = intent.conversationId,
                packageName = intent.packageName,
            )
        }
    }

    private suspend fun createAndLaunch(
        conversationId: String,
        packageName: String,
    ) {
        if (currentState.isCreating) return
        val screens = findService<Screens>()
        if (screens == null) {
            sendEffect(VirtualDisplayEffect.Failed("SERVICE_UNAVAILABLE"))
            return
        }
        updateState { copy(creatingPackageName = packageName) }
        try {
            // WHY: manual virtual display launch counts as explicit phone-use consent.
            XRepo.setPhoneUseConsentGranted(true)
            when (val result = screens.openWindow(conversationId, VirtualDisplayOrientation.Portrait)) {
                is OpenResult.Opened -> {
                    val info = result.info
                    if (info.kind != ScreenKind.VirtualDisplay) {
                        sendEffect(VirtualDisplayEffect.Failed("UNKNOWN_SCREEN"))
                        return
                    }
                    var keep = false
                    try {
                        val target = screens.get(info.id, conversationId)
                            ?.takeIf { it.id == info.id && it.kind == ScreenKind.VirtualDisplay }
                        val shown = target?.show(ShowTarget.PackageName(packageName))
                        if (shown is ShowResult.Shown) {
                            keep = true
                            AppScreens.selectWindow(conversationId, info.id)
                            sendEffect(VirtualDisplayEffect.CreatedAndClose)
                        } else {
                            sendEffect(VirtualDisplayEffect.Failed((shown as? ShowResult.Failed)?.code ?: "UNKNOWN_SCREEN"))
                        }
                    } finally {
                        if (!keep) withContext(NonCancellable) { screens.close(info.id, conversationId) }
                    }
                }

                is OpenResult.Rejected -> {
                    Logger.w(LOG_TAG, "open virtual display rejected code=${result.code}")
                    sendEffect(VirtualDisplayEffect.Failed(result.code))
                }

                is OpenResult.Unsupported -> {
                    sendEffect(VirtualDisplayEffect.Failed("UNSUPPORTED"))
                }
            }
        } finally {
            updateState { copy(creatingPackageName = null) }
        }
    }

    private companion object {
        const val LOG_TAG = "niki914_zafiro_VirtualDisplayVM"
    }
}
