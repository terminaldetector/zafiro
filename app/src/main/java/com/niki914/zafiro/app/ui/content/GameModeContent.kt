package com.niki914.zafiro.app.ui.content

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.niki914.uikit.infra.component.settings.SettingsPageSpec
import com.niki914.uikit.infra.component.settings.SettingsRowAction
import com.niki914.uikit.infra.component.settings.SettingsRowSpec
import com.niki914.uikit.infra.component.settings.SettingsSectionSpec
import com.niki914.uikit.infra.component.settings.SettingsSpecPageContent
import com.niki914.uikit.infra.nav.pageViewModel
import com.niki914.uikit.textfield.ZafiroOutlinedTextField
import com.niki914.zafiro.app.R
import com.niki914.zafiro.app.game.GameSession
import com.niki914.zafiro.app.game.GameSessionResult
import com.niki914.zafiro.app.ui.model.GameModeIntent
import com.niki914.zafiro.app.ui.model.GameModeViewModel

@Composable
internal fun GameModeContent(viewModel: GameModeViewModel = pageViewModel()) {
    val state by viewModel.uiStateFlow.collectAsState()
    val result = state.result
    val status = when {
        state.stopping -> stringResource(R.string.ui_game_mode_stopping)
        state.running -> stringResource(R.string.ui_game_mode_progress, state.actionCount, GameSession.ACTION_LIMIT)
        state.stopped -> stringResource(R.string.ui_game_mode_stopped)
        result is GameSessionResult.Completed -> result.report
        result is GameSessionResult.Failed -> when (result.code) {
            "ANDROID_VERSION" -> stringResource(R.string.ui_game_mode_android_required)
            "MODEL_MISSING" -> stringResource(R.string.ui_game_mode_model_missing)
            "VISION_REQUIRED" -> stringResource(R.string.ui_game_mode_vision_required)
            else -> stringResource(R.string.ui_game_mode_failed, result.code)
        }
        result == GameSessionResult.LimitReached -> stringResource(R.string.ui_game_mode_action_limit)
        result == GameSessionResult.TimedOut -> stringResource(R.string.ui_game_mode_timeout)
        else -> null
    }
    val sessionAction = SettingsRowSpec.Action(
        id = if (state.running) "stop" else "start",
        title = stringResource(if (state.running) R.string.ui_game_mode_stop else R.string.ui_game_mode_start),
        enabled = state.canStart || (state.running && !state.stopping),
    )
    SettingsSpecPageContent(
        spec = SettingsPageSpec(
            description = stringResource(R.string.ui_game_mode_description),
            sections = listOf(
                SettingsSectionSpec(
                    rows = listOfNotNull(
                        sessionAction,
                        status?.let { SettingsRowSpec.Message(title = it) },
                    ),
                ),
            ),
        ),
        contentBeforeSections = {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ZafiroOutlinedTextField(
                    value = state.packageName,
                    onValueChange = { viewModel.sendIntent(GameModeIntent.SetPackage(it)) },
                    placeholder = stringResource(R.string.ui_game_mode_package),
                    enabled = !state.running,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                ZafiroOutlinedTextField(
                    value = state.objective,
                    onValueChange = { viewModel.sendIntent(GameModeIntent.SetObjective(it)) },
                    placeholder = stringResource(R.string.ui_game_mode_objective),
                    enabled = !state.running,
                    minLines = 2,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        onAction = { action ->
            if (action is SettingsRowAction.Click) {
                when (action.id) {
                    "start" -> viewModel.sendIntent(GameModeIntent.Start)
                    "stop" -> viewModel.sendIntent(GameModeIntent.Stop)
                    else -> Unit
                }
            }
        },
    )
}
