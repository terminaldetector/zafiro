package com.niki914.zafiro.app.ui.home

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.niki914.uikit.button.ZafiroTonalButton
import com.niki914.uikit.dialog.ZafiroDialog
import com.niki914.uikit.dialog.ZafiroDialogButton
import com.niki914.uikit.infra.component.ZafiroChip
import com.niki914.uikit.infra.nav.pageViewModel
import com.niki914.uikit.textfield.ZafiroOutlinedTextField
import com.niki914.zafiro.app.R
import com.niki914.zafiro.app.parallel.ParallelTask
import com.niki914.zafiro.app.parallel.RecurringTask
import com.niki914.zafiro.app.ui.content.GameModeContent
import com.niki914.zafiro.app.ui.model.GameModeViewModel
import com.niki914.zafiro.app.ui.model.home.ParallelPanelIntent
import com.niki914.zafiro.app.ui.model.home.ParallelPanelState
import com.niki914.zafiro.app.ui.model.home.ParallelPanelViewModel
import com.niki914.zafiro.app.ui.model.home.ParallelTab
import com.niki914.zafiro.app.ui.model.home.ScheduleAction
import com.niki914.zafiro.app.ui.model.home.active
import com.niki914.zafiro.app.ui.model.home.recurrencePeriods
import java.text.DateFormat
import java.util.Date

@Composable
internal fun ParallelEntry(viewModel: ParallelPanelViewModel, onOpen: () -> Unit) {
    val state by viewModel.uiStateFlow.collectAsState()
    val game by pageViewModel<GameModeViewModel>().uiStateFlow.collectAsState()
    val active = state.activeCount + if (game.running) 1 else 0
    val label = if (state.approvals + state.proposals > 0) {
        stringResource(R.string.parallel_review_count, state.proposals, state.approvals)
    } else stringResource(R.string.parallel_count, active, state.schedules.size)
    ZafiroTonalButton(
        text = label,
        onClick = {
            onOpen()
            viewModel.sendIntent(ParallelPanelIntent.Show)
        },
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
        buttonHeight = 36.dp,
    )
}

@Composable
internal fun ParallelPanel(viewModel: ParallelPanelViewModel, onConversation: (String) -> Unit) {
    val state by viewModel.uiStateFlow.collectAsState()
    // The home page owns the session even while its dialog or the game tab is hidden.
    val gameViewModel = pageViewModel<GameModeViewModel>()
    val game by gameViewModel.uiStateFlow.collectAsState()
    val latestOpen by rememberUpdatedState(onConversation)
    val focus = LocalFocusManager.current
    LaunchedEffect(viewModel) {
        viewModel.uiEffect.collect { latestOpen(it) }
    }
    val task = state.reviewed
    val action = state.decision?.action
    val send = viewModel::sendIntent
    val back = task != null || state.creating && state.schedules.isNotEmpty()
    val close = if (back) ParallelPanelIntent.Back else ParallelPanelIntent.Hide
    val tabScroll = rememberScrollState()
    key(state.tab, state.editing, task?.id) {
        ZafiroDialog(
            visible = state.visible,
            onDismissRequest = { send(close) },
            title = {
                if (task != null && action != null) {
                    Text(stringResource(action.label()), style = MaterialTheme.typography.titleLarge)
                } else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(tabScroll),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (tab in ParallelTab.entries) {
                            val title = stringResource(when (tab) {
                                ParallelTab.Regular -> R.string.parallel_regular
                                ParallelTab.Now -> R.string.parallel_now
                                ParallelTab.Game -> R.string.parallel_game
                            })
                            val mark = when (tab) {
                                ParallelTab.Regular -> state.schedules.any { it.status == "approval" || it.status == "proposed" }
                                ParallelTab.Now -> state.tasks.any { it.status == "approval" }
                                ParallelTab.Game -> game.running
                            }
                            ZafiroChip(
                                selected = tab == state.tab,
                                onClick = { if (tab != state.tab) send(ParallelPanelIntent.Tab(tab)) },
                                label = if (mark) "• $title" else title,
                            )
                        }
                    }
                    if (state.tab == ParallelTab.Game && game.running) {
                        Text(stringResource(R.string.parallel_game_progress, game.actionCount),
                            color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                    }
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    if (state.failed) Text(stringResource(R.string.parallel_error), color = MaterialTheme.colorScheme.error)
                    when {
                        task != null && action != null -> {
                            Text(task.text)
                            Text(period(task.minutes), color = MaterialTheme.colorScheme.primary)
                            val notice = when (action) {
                                ScheduleAction.Approve, ScheduleAction.Resume -> R.string.parallel_cost
                                ScheduleAction.Run -> R.string.parallel_run_notice
                                ScheduleAction.Remove, ScheduleAction.Reject -> R.string.parallel_remove_notice
                                ScheduleAction.Pause -> R.string.parallel_pause_notice
                            }
                            Text(stringResource(notice), style = MaterialTheme.typography.bodyMedium)
                            ZafiroTonalButton(text = stringResource(action.label()), onClick = { send(ParallelPanelIntent.Confirm) })
                        }
                        // ZafiroDialog owns the single scrollable area.
                        state.tab == ParallelTab.Game -> GameModeContent(viewModel = gameViewModel, embedded = true)
                        state.editing -> ScheduleForm(state, send)
                        state.regular -> {
                            Text(stringResource(R.string.parallel_capacity, state.schedules.size),
                                style = MaterialTheme.typography.labelMedium)
                            for (entry in state.schedules) key(entry.id) { ScheduleCard(entry, send) }
                        }
                        else -> {
                            Text(stringResource(if (state.activeCount >= com.niki914.zafiro.app.parallel.TASK_CAPACITY) R.string.parallel_limit else R.string.parallel_hint),
                                style = MaterialTheme.typography.bodySmall)
                            ZafiroOutlinedTextField(
                                value = state.draft,
                                onValueChange = { send(ParallelPanelIntent.Draft(it)) },
                                placeholder = stringResource(R.string.parallel_prompt),
                                maxLines = 4, modifier = Modifier.fillMaxWidth(),
                            )
                            for (item in state.tasks) key(item.id) { ParallelItem(item, send) }
                        }
                    }
                }
            },
            actions = {
                ZafiroDialogButton(
                    text = stringResource(when {
                        back -> R.string.parallel_back
                        state.tab == ParallelTab.Game && game.running -> R.string.parallel_minimize
                        else -> R.string.parallel_close
                    }),
                    onClick = { send(close) },
                )
                if (task == null && !state.editing && state.tab != ParallelTab.Game) {
                    ZafiroDialogButton(
                        text = stringResource(if (state.regular) R.string.parallel_new else R.string.parallel_start),
                        enabled = if (state.regular) state.schedules.size < 12 else state.canStart,
                        isPrimary = true,
                        onClick = {
                            focus.clearFocus()
                            send(if (state.regular) ParallelPanelIntent.New else ParallelPanelIntent.Start)
                        },
                    )
                }
            },
        )
    }
}

@Composable
private fun period(minutes: Int) = when {
    minutes == 1440 -> stringResource(R.string.parallel_day)
    minutes >= 60 -> stringResource(R.string.parallel_hours, minutes / 60)
    else -> stringResource(R.string.parallel_minutes, minutes)
}

@Composable
private fun ScheduleForm(state: ParallelPanelState, send: (ParallelPanelIntent) -> Unit) {
    val focus = LocalFocusManager.current
    ZafiroOutlinedTextField(
        value = state.request, onValueChange = { send(ParallelPanelIntent.Request(it)) },
        placeholder = stringResource(R.string.parallel_repeat_prompt), maxLines = 4, modifier = Modifier.fillMaxWidth(),
    )
    if (state.request.isNotEmpty()) {
        Text(stringResource(R.string.parallel_length, state.request.trim().length),
            color = if (state.request.trim().length > 2000) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelSmall)
    }
    for (line in recurrencePeriods.chunked(3)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (minutes in line) {
                ZafiroChip(
                    selected = state.minutes == minutes,
                    label = period(minutes),
                    onClick = { send(ParallelPanelIntent.Period(minutes)) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
    Text(stringResource(R.string.parallel_cost), style = MaterialTheme.typography.bodySmall)
    ZafiroTonalButton(
        text = stringResource(R.string.parallel_create, period(state.minutes)),
        onClick = {
            focus.clearFocus()
            send(ParallelPanelIntent.Add)
        },
        enabled = state.canAdd,
    )
}

private fun ScheduleAction.label() = when (this) {
    ScheduleAction.Approve -> R.string.parallel_approve
    ScheduleAction.Reject -> R.string.parallel_reject
    ScheduleAction.Resume -> R.string.parallel_resume
    ScheduleAction.Pause -> R.string.parallel_pause
    ScheduleAction.Remove -> R.string.parallel_remove
    ScheduleAction.Run -> R.string.parallel_run
}

@Composable
private fun ScheduleCard(entry: RecurringTask, send: (ParallelPanelIntent) -> Unit) {
    val label = when (entry.status) {
        "proposed" -> R.string.parallel_proposed
        "approval" -> R.string.parallel_approval
        "running" -> R.string.parallel_running
        "paused" -> R.string.parallel_paused
        "failed" -> R.string.parallel_failed
        "busy" -> R.string.parallel_busy
        "done" -> R.string.parallel_done
        "cancelled" -> R.string.parallel_cancelled
        else -> R.string.parallel_scheduled
    }
    val proposed = entry.status == "proposed"
    val formatter = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
    HorizontalDivider()
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.parallel_status, period(entry.minutes), stringResource(label)),
            color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
        Text(entry.text, style = MaterialTheme.typography.titleSmall, maxLines = 4, overflow = TextOverflow.Ellipsis)
        if (entry.enabled && entry.next > 0) {
            Text(stringResource(R.string.parallel_next, formatter.format(Date(entry.next))), style = MaterialTheme.typography.bodySmall)
        }
        if (entry.last > 0) {
            Text(stringResource(R.string.parallel_last, formatter.format(Date(entry.last))), style = MaterialTheme.typography.bodySmall)
        }
        if (entry.result.isNotBlank()) {
            Text(entry.result, maxLines = 5, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
        }
        if (proposed) {
            ZafiroTonalButton(
                text = stringResource(R.string.parallel_approve), buttonHeight = 44.dp,
                onClick = { send(ParallelPanelIntent.Review(entry.id, ScheduleAction.Approve)) },
            )
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (!entry.conversationId.isNullOrBlank()) {
                    ZafiroTonalButton(
                        text = stringResource(R.string.parallel_open), modifier = Modifier.weight(1f), buttonHeight = 40.dp,
                        onClick = { send(ParallelPanelIntent.Open(entry.id)) },
                    )
                }
                ZafiroTonalButton(
                    text = stringResource(R.string.parallel_run), modifier = Modifier.weight(1f), buttonHeight = 40.dp,
                    enabled = entry.status != "running" && entry.status != "approval",
                    onClick = { send(ParallelPanelIntent.Review(entry.id, ScheduleAction.Run)) },
                )
            }
        }
        val controls = if (proposed) listOf(ScheduleAction.Reject)
            else listOf(if (entry.enabled) ScheduleAction.Pause else ScheduleAction.Resume, ScheduleAction.Remove)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (action in controls) {
                ZafiroTonalButton(
                    text = stringResource(action.label()), modifier = Modifier.weight(1f), buttonHeight = 40.dp,
                    onClick = { send(ParallelPanelIntent.Review(entry.id, action)) },
                )
            }
        }
    }
}

@Composable
private fun ParallelItem(task: ParallelTask, send: (ParallelPanelIntent) -> Unit) {
    val label = when (task.status) {
        "approval" -> R.string.parallel_approval
        "queued" -> R.string.parallel_queued
        "stopping" -> R.string.parallel_stopping
        "done" -> R.string.parallel_done
        "cancelled" -> R.string.parallel_cancelled
        "failed" -> R.string.parallel_failed
        else -> R.string.parallel_running
    }
    val colors = MaterialTheme.colorScheme
    val tint = when (task.status) {
        "failed" -> colors.error
        "approval", "running" -> colors.primary
        else -> colors.onSurfaceVariant
    }
    HorizontalDivider()
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val caption = if (task.status == "queued") stringResource(label, task.priority) else stringResource(label)
        Text(caption, style = MaterialTheme.typography.labelLarge, color = tint)
        Text(task.title, style = MaterialTheme.typography.titleSmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
        if (task.result.isNotBlank()) {
            Text(task.result, style = MaterialTheme.typography.bodyMedium, maxLines = 6, overflow = TextOverflow.Ellipsis)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!task.conversationId.isNullOrBlank()) {
                ZafiroTonalButton(
                    text = stringResource(R.string.parallel_open),
                    onClick = { send(ParallelPanelIntent.Open(task.id)) },
                    modifier = Modifier.weight(1f),
                    buttonHeight = 40.dp,
                )
            }
            ZafiroTonalButton(
                text = stringResource(if (task.active) R.string.parallel_stop else R.string.parallel_clear),
                onClick = {
                    if (task.active) send(ParallelPanelIntent.Stop(task.id))
                    else send(ParallelPanelIntent.Dismiss(task.id))
                },
                enabled = task.status != "stopping",
                modifier = Modifier.weight(1f),
                buttonHeight = 40.dp,
            )
        }
    }
}
