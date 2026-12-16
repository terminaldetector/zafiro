package com.niki914.zafiro.app.ui.model

import androidx.lifecycle.viewModelScope
import com.niki914.logging.Logger
import com.niki914.uikit.base.ComposeMVIViewModel
import com.niki914.zafiro.app.game.GameMetrics
import com.niki914.zafiro.app.game.GameProfile
import com.niki914.zafiro.app.game.GameSession
import com.niki914.zafiro.app.game.GameSessionResult
import com.niki914.zafiro.app.game.distinctFrom
import com.niki914.zafiro.app.game.gameProfiles
import com.niki914.zafiro.repo.XRepo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

internal data class GameModeState(
    val packageName: String = "",
    val objective: String = "",
    val profiles: List<GameProfile> = emptyList(),
    val reason: GameProfile? = null,
    val decision: GameProfile? = null,
    val paired: Boolean = false,
    val actionCount: Int = 0,
    val metrics: GameMetrics = GameMetrics(),
    val running: Boolean = false,
    val stopping: Boolean = false,
    val stopped: Boolean = false,
    val result: GameSessionResult? = null,
) {
    val validPair: Boolean get() = reason != null && decision?.distinctFrom(reason) == true
    val canStart: Boolean
        get() = !running && PACKAGE_NAME.matches(packageName.trim()) && objective.isNotBlank() &&
            reason != null && reason in profiles && (!paired || validPair && decision in profiles)

    fun refresh(available: List<GameProfile>, preferred: GameProfile? = reason): GameModeState {
        val first = preferred?.takeIf { it in available } ?: available.firstOrNull()
        val others = available.filter { first != null && it.distinctFrom(first) }
        return copy(profiles = available, reason = first, decision = decision?.takeIf { it in others } ?: others.firstOrNull())
    }

    private companion object {
        val PACKAGE_NAME = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
    }
}

internal sealed interface GameModeIntent {
    data class SetPackage(val value: String) : GameModeIntent
    data class SetObjective(val value: String) : GameModeIntent
    data class PairModels(val enabled: Boolean) : GameModeIntent
    data class Select(val profile: GameProfile, val asDecision: Boolean) : GameModeIntent
    data object Start : GameModeIntent
    data object Stop : GameModeIntent
}

// Both entry points observe the same live run. A second panel can stop it but cannot create another driver.
internal class GameModeViewModel : ComposeMVIViewModel<GameModeIntent, GameModeState, Nothing>() {
    override fun initUiState() = GameModeState()

    init {
        viewModelScope.launch {
            XRepo.llmConfigs.revision.collect {
                available = XRepo.llmConfigs.document().gameProfiles()
                if (!shared.value.running) shared.value = shared.value.refresh(available)
            }
        }
        viewModelScope.launch {
            shared.collect { value -> updateState { value } }
        }
    }

    override suspend fun handleIntent(intent: GameModeIntent) {
        val state = shared.value
        if (state.running) {
            if (intent == GameModeIntent.Stop && !state.stopping) {
                shared.value = state.copy(stopping = true)
                sessionJob?.cancel()
            }
            return
        }
        val editing = state.copy(result = null, stopped = false, actionCount = 0, metrics = GameMetrics())
        when (intent) {
            is GameModeIntent.SetPackage -> shared.value = editing.copy(packageName = intent.value.take(255))
            is GameModeIntent.SetObjective -> shared.value = editing.copy(objective = intent.value.take(1500))
            is GameModeIntent.PairModels -> shared.value = editing.copy(paired = intent.enabled)
            is GameModeIntent.Select -> if (intent.profile in available) {
                shared.value = if (intent.asDecision) editing.copy(decision = intent.profile)
                    else editing.refresh(available, intent.profile)
            }
            GameModeIntent.Start -> if (state.canStart) start(editing)
            GameModeIntent.Stop -> Unit
        }
    }

    private fun start(state: GameModeState) {
        val reason = state.reason ?: return
        shared.value = state.copy(running = true)
        sessionJob = viewModelScope.launch {
            try {
                val result = GameSession().run(
                    packageName = state.packageName.trim(),
                    objective = state.objective.trim(),
                    reason = reason,
                    decision = state.decision.takeIf { state.paired },
                    onMetrics = { shared.value = shared.value.copy(metrics = it) },
                    onAction = { shared.value = shared.value.copy(actionCount = it) },
                )
                shared.value = shared.value.copy(result = result)
            } catch (error: CancellationException) {
                shared.value = shared.value.copy(stopped = true)
                throw error
            } catch (error: Exception) {
                Logger.e(LOG_TAG, "Game session failed", error)
                shared.value = shared.value.copy(result = GameSessionResult.Failed("SESSION_FAILED"))
            } finally {
                shared.value = shared.value.copy(running = false, stopping = false,
                    metrics = shared.value.metrics.copy(planning = false)).refresh(available)
            }
        }
    }

    private companion object {
        const val LOG_TAG = "niki914_zafiro_GameModeViewModel"
        val shared = MutableStateFlow(GameModeState())
        var available = emptyList<GameProfile>()
        var sessionJob: Job? = null
    }
}
