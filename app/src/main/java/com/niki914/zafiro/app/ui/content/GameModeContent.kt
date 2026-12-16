package com.niki914.zafiro.app.ui.content

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import com.niki914.uikit.button.ZafiroTonalButton
import com.niki914.uikit.infra.component.ZafiroChip
import com.niki914.zafiro.app.game.GameProfile
import com.niki914.zafiro.app.game.distinctFrom
import com.niki914.uikit.infra.component.settings.SettingsSpecPageContent
import com.niki914.uikit.infra.nav.pageViewModel
import com.niki914.uikit.textfield.ZafiroOutlinedTextField
import com.niki914.zafiro.app.R
import com.niki914.zafiro.app.game.GameSession
import com.niki914.zafiro.app.game.GameSessionResult
import com.niki914.zafiro.app.ui.model.GameModeIntent
import com.niki914.zafiro.app.ui.model.GameModeViewModel

@Composable
internal fun GameModeContent(viewModel: GameModeViewModel = pageViewModel(), embedded: Boolean = false) {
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
    val send = viewModel::sendIntent
    val controls: @Composable () -> Unit = {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = if (embedded) 0.dp else 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (state.running) {
                ZafiroTonalButton(
                    text = stringResource(R.string.ui_game_mode_stop),
                    onClick = { send(GameModeIntent.Stop) },
                    enabled = !state.stopping, modifier = Modifier.fillMaxWidth(),
                )
            }
            if (status != null) Text(status, style = MaterialTheme.typography.titleSmall)
            val stats = state.metrics
            if (state.running || stats.decisionMs > 0) {
                Text(stringResource(R.string.game_decision_ms, stats.decisionMs),
                    style = MaterialTheme.typography.bodySmall)
                if (state.paired) Text(
                    stringResource(R.string.game_plan_stats, stats.planMs, stats.plansUsed, stats.missedPlans) +
                        if (stats.planning) " …" else "",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (paired in listOf(false, true)) {
                    ZafiroChip(selected = state.paired == paired,
                        label = stringResource(if (paired) R.string.game_pair else R.string.game_solo),
                        enabled = !state.running, modifier = Modifier.weight(1f),
                        onClick = { send(GameModeIntent.PairModels(paired)) })
                }
            }
            Text(stringResource(if (state.paired) R.string.game_pair_help else R.string.game_solo_help),
                style = MaterialTheme.typography.bodySmall)
            if (state.profiles.isEmpty()) {
                Text(stringResource(R.string.ui_game_mode_vision_required))
            } else {
                ProfileChoice(stringResource(R.string.game_reason), state.profiles, state.reason, !state.running) {
                    send(GameModeIntent.Select(it, false))
                }
                if (state.paired) {
                    val candidates = state.profiles.filter { profile -> state.reason?.let { profile.distinctFrom(it) } == true }
                    if (candidates.isEmpty()) Text(stringResource(R.string.game_need_pair))
                    else ProfileChoice(stringResource(R.string.game_decision), candidates, state.decision, !state.running) {
                        send(GameModeIntent.Select(it, true))
                    }
                }
            }
            ZafiroOutlinedTextField(
                value = state.packageName,
                onValueChange = { send(GameModeIntent.SetPackage(it)) },
                placeholder = stringResource(R.string.ui_game_mode_package),
                enabled = !state.running, singleLine = true, modifier = Modifier.fillMaxWidth(),
            )
            ZafiroOutlinedTextField(
                value = state.objective,
                onValueChange = { send(GameModeIntent.SetObjective(it)) },
                placeholder = stringResource(R.string.ui_game_mode_objective),
                enabled = !state.running, minLines = 2, maxLines = 5, modifier = Modifier.fillMaxWidth(),
            )
            if (!state.running) {
                Text(stringResource(R.string.ui_game_mode_description), style = MaterialTheme.typography.bodySmall)
                ZafiroTonalButton(
                    text = stringResource(R.string.ui_game_mode_start),
                    onClick = { send(GameModeIntent.Start) },
                    enabled = state.canStart, modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
    if (embedded) controls() else SettingsSpecPageContent(
        spec = SettingsPageSpec(description = "", sections = emptyList()),
        contentBeforeSections = { controls() }, onAction = {},
    )
}

@Composable
private fun ProfileChoice(title: String, profiles: List<GameProfile>, selected: GameProfile?,
                          enabled: Boolean, choose: (GameProfile) -> Unit) {
    Text("$title · ${selected?.model.orEmpty()}", style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        profiles.forEach { item ->
            ZafiroChip(selected = item == selected, label = item.label, enabled = enabled, onClick = { choose(item) })
        }
    }
}
