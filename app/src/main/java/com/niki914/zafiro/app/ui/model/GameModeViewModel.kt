package com.niki914.zafiro.app.ui.model

import androidx.lifecycle.viewModelScope
import com.niki914.logging.Logger
import com.niki914.uikit.base.ComposeMVIViewModel
import com.niki914.zafiro.app.game.GameSession
import com.niki914.zafiro.app.game.GameSessionResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal data class GameModeState(
    val packageName: String = "",
    val objective: String = "",
    val actionCount: Int = 0,
    val running: Boolean = false,
    val stopping: Boolean = false,
    val stopped: Boolean = false,
    val result: GameSessionResult? = null,
) {
    val canStart: Boolean
        get() = !running && PACKAGE_NAME.matches(packageName.trim()) && objective.isNotBlank()

    private companion object {
        val PACKAGE_NAME = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
    }
}

internal sealed interface GameModeIntent {
    data class SetPackage(val value: String) : GameModeIntent
    data class SetObjective(val value: String) : GameModeIntent
    data object Start : GameModeIntent
    data object Stop : GameModeIntent
}

internal class GameModeViewModel : ComposeMVIViewModel<GameModeIntent, GameModeState, Nothing>() {
    private var sessionJob: Job? = null

    override fun initUiState() = GameModeState()

    override suspend fun handleIntent(intent: GameModeIntent) {
        when (intent) {
            is GameModeIntent.SetPackage -> {
                if (!currentState.running) updateState { copy(packageName = intent.value.take(255)) }
            }
            is GameModeIntent.SetObjective -> {
                if (!currentState.running) updateState { copy(objective = intent.value.take(1500)) }
            }
            GameModeIntent.Start -> start()
            GameModeIntent.Stop -> {
                if (currentState.running && !currentState.stopping) {
                    updateState { copy(stopping = true) }
                    sessionJob?.cancel()
                }
            }
        }
    }

    private fun start() {
        val state = currentState
        if (!state.canStart) return
        updateState { copy(actionCount = 0, running = true, stopped = false, result = null) }
        sessionJob = viewModelScope.launch {
            try {
                val result = GameSession().run(state.packageName.trim(), state.objective.trim()) { count ->
                    updateState { copy(actionCount = count) }
                }
                updateState { copy(result = result) }
            } catch (error: CancellationException) {
                updateState { copy(stopped = true) }
                throw error
            } catch (error: Exception) {
                Logger.e(LOG_TAG, "Game session failed", error)
                updateState { copy(result = GameSessionResult.Failed("SESSION_FAILED")) }
            } finally {
                updateState { copy(running = false, stopping = false) }
            }
        }
    }

    private companion object {
        const val LOG_TAG = "niki914_zafiro_GameModeViewModel"
    }
}
