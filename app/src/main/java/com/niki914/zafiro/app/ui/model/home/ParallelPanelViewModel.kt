package com.niki914.zafiro.app.ui.model.home

import androidx.lifecycle.viewModelScope
import com.niki914.uikit.base.ComposeMVIViewModel
import com.niki914.zafiro.api.AgentManager
import com.niki914.zafiro.app.parallel.ParallelTask
import com.niki914.zafiro.app.parallel.TASK_CAPACITY
import com.niki914.zafiro.app.parallel.ParallelTasks
import com.niki914.zafiro.app.parallel.RecurringTask
import com.niki914.zafiro.app.parallel.RecurringTasks
import com.niki914.zafiro.service.requireService
import kotlinx.coroutines.launch

internal val ParallelTask.active: Boolean
    get() = status == "queued" || status == "running" || status == "approval" || status == "stopping"

internal val recurrencePeriods = listOf(15, 30, 60, 180, 360, 720, 1440)

internal enum class ParallelTab { Regular, Now, Game }

internal enum class ScheduleAction { Approve, Resume, Pause, Remove, Reject, Run }

internal data class ParallelPanelState(
    val tab: ParallelTab = ParallelTab.Regular,
    val schedules: List<RecurringTask> = emptyList(),
    val creating: Boolean = false,
    val request: String = "",
    val minutes: Int = 60,
    val decision: ParallelPanelIntent.Review? = null,
    val tasks: List<ParallelTask> = emptyList(),
    val visible: Boolean = false,
    val draft: String = "",
    val failed: Boolean = false,
) {
    val regular get() = tab == ParallelTab.Regular
    val activeCount get() = tasks.count { it.active }
    val proposals get() = schedules.count { it.status == "proposed" }
    val approvals get() = tasks.count { it.status == "approval" } +
        schedules.count { it.status == "approval" && it.conversationId !in pendingConversations }
    private val pendingConversations get() = tasks.filter { it.status == "approval" }.mapNotNull { it.conversationId }.toSet()
    val editing get() = regular && (creating || schedules.isEmpty())
    val canAdd get() = request.trim().length in 1..2000 && schedules.size < 12
    val reviewed get() = schedules.firstOrNull { it.id == decision?.id }
    val canStart get() = draft.isNotBlank() && activeCount < TASK_CAPACITY
}

internal sealed interface ParallelPanelIntent {
    class Tab(val value: ParallelTab) : ParallelPanelIntent
    class Request(val text: String) : ParallelPanelIntent
    class Period(val minutes: Int) : ParallelPanelIntent
    class Review(val id: String, val action: ScheduleAction) : ParallelPanelIntent
    data object New : ParallelPanelIntent
    data object Add : ParallelPanelIntent
    data object Confirm : ParallelPanelIntent
    data object Back : ParallelPanelIntent
    data object Show : ParallelPanelIntent
    data object Hide : ParallelPanelIntent
    class Draft(val text: String) : ParallelPanelIntent
    data object Start : ParallelPanelIntent
    class Stop(val id: String) : ParallelPanelIntent
    class Dismiss(val id: String) : ParallelPanelIntent
    class Open(val id: String) : ParallelPanelIntent
}

internal class ParallelPanelViewModel :
    ComposeMVIViewModel<ParallelPanelIntent, ParallelPanelState, String>() {
    override fun initUiState() = ParallelPanelState(tasks = ParallelTasks.state.value, schedules = RecurringTasks.state.value)

    init {
        viewModelScope.launch {
            RecurringTasks.state.collect { items ->
                val ordered = items.sortedBy {
                    when (it.status) {
                        "proposed" -> 0
                        "approval" -> 1
                        "running" -> 2
                        "paused" -> 4
                        else -> 3
                    }
                }
                updateState {
                    copy(schedules = ordered, decision = decision?.takeIf { pending ->
                        ordered.any { it.id == pending.id && pending.action.validFor(it) }
                    })
                }
            }
        }
        viewModelScope.launch {
            ParallelTasks.state.collect { items ->
                // Put actionable approvals first, then live jobs, then most recent results.
                val ordered = items.filter { it.status == "approval" } +
                    items.filter { it.active && it.status != "approval" && it.status != "queued" } +
                    items.filter { it.status == "queued" }.sortedByDescending { it.priority } +
                    items.filterNot { it.active }.asReversed()
                updateState { copy(tasks = ordered) }
            }
        }
    }

    override suspend fun handleIntent(intent: ParallelPanelIntent) {
        when (intent) {
            ParallelPanelIntent.Show -> updateState {
                copy(
                    visible = true,
                    tab = if (tab == ParallelTab.Game) ParallelTab.Game else ParallelTab.Regular,
                    creating = false,
                    decision = null,
                    failed = false,
                )
            }
            is ParallelPanelIntent.Tab -> updateState {
                copy(tab = intent.value, creating = false, failed = false, decision = null)
            }
            ParallelPanelIntent.New -> updateState { copy(creating = true, failed = false) }
            ParallelPanelIntent.Back -> updateState { copy(decision = null, creating = false, failed = false) }
            is ParallelPanelIntent.Request -> updateState { copy(request = intent.text, creating = true, failed = false) }
            is ParallelPanelIntent.Period -> if (intent.minutes in recurrencePeriods) {
                updateState { copy(minutes = intent.minutes) }
            }
            ParallelPanelIntent.Add -> {
                val state = currentState
                if (!state.editing || !state.canAdd) return
                if (RecurringTasks.add(state.request.trim(), state.minutes)) {
                    updateState { copy(creating = false, request = "", failed = false) }
                } else updateState { copy(failed = true) }
            }
            is ParallelPanelIntent.Review -> {
                val task = currentState.schedules.firstOrNull { it.id == intent.id } ?: return
                if (intent.action.validFor(task)) updateState { copy(decision = intent, failed = false) }
            }
            ParallelPanelIntent.Confirm -> {
                val pending = currentState.decision ?: return
                val task = RecurringTasks.state.value.firstOrNull { it.id == pending.id } ?: return
                if (!pending.action.validFor(task)) return
                updateState { copy(decision = null, failed = false) }
                when (pending.action) {
                    ScheduleAction.Reject, ScheduleAction.Remove -> RecurringTasks.remove(task.id)
                    ScheduleAction.Run -> if (!RecurringTasks.runNow(task.id)) updateState { copy(failed = true) }
                    else -> RecurringTasks.toggle(task.id)
                }
            }
            ParallelPanelIntent.Hide -> updateState { copy(visible = false) }
            is ParallelPanelIntent.Draft -> updateState { copy(draft = intent.text, failed = false) }
            ParallelPanelIntent.Start -> {
                if (currentState.tab != ParallelTab.Now || !currentState.canStart) return
                val owner = requireService<AgentManager>().main
                if (ParallelTasks.start(owner, currentState.draft.trim())) {
                    updateState { copy(draft = "", failed = false) }
                } else {
                    updateState { copy(failed = true) }
                }
            }
            is ParallelPanelIntent.Stop -> ParallelTasks.stop(intent.id)
            is ParallelPanelIntent.Dismiss -> ParallelTasks.dismiss(intent.id)
            is ParallelPanelIntent.Open -> {
                val target = if (currentState.regular) {
                    currentState.schedules.firstOrNull { it.id == intent.id }?.conversationId
                } else currentState.tasks.firstOrNull { it.id == intent.id }?.conversationId
                if (target.isNullOrBlank()) return
                updateState { copy(visible = false) }
                sendEffect(target)
            }
        }
    }
}

private fun ScheduleAction.validFor(task: RecurringTask): Boolean = when (this) {
    ScheduleAction.Approve, ScheduleAction.Reject -> task.status == "proposed" && !task.enabled
    ScheduleAction.Resume -> !task.enabled && task.status != "proposed"
    ScheduleAction.Pause -> task.enabled
    ScheduleAction.Remove -> task.status != "proposed"
    ScheduleAction.Run -> task.status !in setOf("proposed", "running", "approval")
}
