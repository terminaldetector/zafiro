package com.niki914.zafiro.app.parallel

import androidx.annotation.MainThread
import com.niki914.zafiro.api.Agent
import com.niki914.zafiro.api.AgentManager
import com.niki914.zafiro.api.TurnStart
import com.niki914.zafiro.api.model.AgentState
import com.niki914.zafiro.api.model.Conversation
import com.niki914.zafiro.api.model.Draft
import com.niki914.zafiro.api.model.TurnBlock
import com.niki914.zafiro.api.model.TurnOutcome
import com.niki914.zafiro.service.requireService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.UUID

internal data class ParallelTask(
    val id: String,
    val title: String,
    val status: String,
    val result: String,
    val conversationId: String?,
    val owner: Agent,
)

internal object ParallelTasks {
    private val queue = ParallelTaskQueue(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        createAgent = { requireService<AgentManager>().createTaskAgent(isPersistent = true) },
    )

    val state: StateFlow<List<ParallelTask>> = queue.state

    @MainThread
    fun start(owner: Agent, text: String): Boolean {
        val route = TaskRouting.route(text, busy = true)
        return if (route is TaskRoute.Parallel) start(owner, route) else queue.start(owner, text)
    }

    @MainThread
    fun start(owner: Agent, route: TaskRoute.Parallel) = queue.startBatch(owner, route.requests)

    @MainThread
    fun stop(id: String) = queue.stop(id)

    @MainThread
    fun dismiss(id: String) = queue.dismiss(id)
}

internal class ParallelTaskQueue(
    private val scope: CoroutineScope,
    private val pause: suspend () -> LocalResult = ::pauseCurrentMusic,
    private val createAgent: () -> Agent,
) {
    private val tasks = MutableStateFlow<List<ParallelTask>>(emptyList())
    val state: StateFlow<List<ParallelTask>> = tasks.asStateFlow()
    private val active = mutableMapOf<String, () -> Unit>()

    @MainThread
    fun startBatch(owner: Agent, requests: List<String>): Boolean {
        // Check the entire request before the first side effect. Never replay a partially started batch.
        if (requests.isEmpty() || requests.any(String::isBlank) || requests.size > MAX_ACTIVE - active.size) return false
        var accepted = false
        for (query in requests) {
            if (start(owner, query)) accepted = true
        }
        return accepted
    }

    @MainThread
    fun start(owner: Agent, text: String): Boolean {
        val query = text.trim()
        if (query.isEmpty() || active.size >= MAX_ACTIVE) return false
        val id = UUID.randomUUID().toString()
        tasks.value += ParallelTask(
            id = id,
            title = query.lineSequence().first().take(100),
            status = "running",
            result = "",
            conversationId = null,
            owner = owner,
        )
        if (TaskRouting.pauseMusic(query)) {
            val job = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    val result = pause()
                    complete(id, if (result.confirmed) "done" else "failed", result.message, null)
                } catch (e: CancellationException) {
                    complete(id, "cancelled", "", null)
                    throw e
                } catch (_: RuntimeException) {
                    complete(id, "failed", "", null)
                }
            }
            active[id] = {
                job.cancel()
                if (id in active) complete(id, "cancelled", "", null)
            }
            job.start()
            return true
        }
        val agent = createAgent()
        owner.boundConfigId.takeIf(String::isNotBlank)?.let(agent::bindConfig)
        val interactive = TaskRouting.requestsPhone(query)
        val instructions = if (interactive) PHONE_INSTRUCTIONS else ISOLATION_INSTRUCTIONS
        agent.updateDraft { Draft(text = "$query\n\n$instructions") }
        active[id] = agent::stop
        if (agent.stream(if (interactive) "parallel_phone" else "parallel_task") != TurnStart.Started) {
            complete(id, "failed", "", agent.conversation.value.id?.value)
            return false
        }
        scope.launch {
            val conversationId = agent.conversation.map { it.id?.value }.distinctUntilChanged()
            val (terminal, _) = combine(agent.status, conversationId) { status, branchId ->
                status to branchId
            }.first { (status, branchId) ->
                if (status is AgentState.Idle) {
                    true
                } else {
                    update(id) { task ->
                        task.copy(
                            status = when {
                                task.status == "stopping" || status is AgentState.Stopping -> "stopping"
                                status is AgentState.WaitingApproval -> "approval"
                                else -> "running"
                            },
                            conversationId = branchId,
                        )
                    }
                    false
                }
            }
            val idle = terminal as AgentState.Idle
            val conversation = agent.conversation.value
            val status = when (idle.lastOutcome) {
                TurnOutcome.Completed -> "done"
                TurnOutcome.Interrupted -> "cancelled"
                TurnOutcome.Failed, null -> "failed"
            }
            complete(id, status, resultOf(conversation, idle), conversation.id?.value)
        }
        return true
    }

    @MainThread
    fun stop(id: String) {
        val cancel = active[id] ?: return
        if (task(id)?.status == "stopping") return
        update(id) { it.copy(status = "stopping") }
        cancel()
    }

    @MainThread
    fun dismiss(id: String) {
        if (id !in active) tasks.value = tasks.value.filterNot { it.id == id }
    }

    private fun task(id: String): ParallelTask? = tasks.value.firstOrNull { it.id == id }

    private fun update(id: String, transform: (ParallelTask) -> ParallelTask) {
        tasks.value = tasks.value.map { if (it.id == id) transform(it) else it }
    }

    private fun complete(id: String, status: String, result: String, conversationId: String?) {
        active.remove(id) ?: return
        val finished = task(id)?.copy(status = status, result = result, conversationId = conversationId) ?: return
        if ((status == "done" || (status == "failed" && TaskRouting.pauseMusic(finished.title))) && result.isNotBlank()) {
            finished.owner.recordDialogue(finished.title, result.take(8000))
        }
        val remaining = tasks.value.filterNot { it.id == id }
        val pending = remaining.filter { it.id in active }
        val completed = remaining.filterNot { it.id in active }
        tasks.value = pending + (completed + finished).takeLast(MAX_COMPLETED)
    }

    private fun resultOf(conversation: Conversation, idle: AgentState.Idle): String {
        val blocks = conversation.turns.lastOrNull()?.blocks.orEmpty()
        if (idle.lastOutcome == TurnOutcome.Failed) {
            blocks.filterIsInstance<TurnBlock.Failure>().lastOrNull()?.message
                ?.takeIf(String::isNotBlank)?.let { return it }
        }
        return blocks.filterIsInstance<TurnBlock.Text>()
            .joinToString("\n") { it.text }
            .ifBlank { idle.lastText.orEmpty() }
    }

    private companion object {
        const val MAX_ACTIVE = 3
        const val MAX_COMPLETED = 10
        const val PHONE_INSTRUCTIONS = """
            This independent request has its own tools. For a visible app launch, load phone-use, find the exact
            installed package, and call open with kind global and screen phone. Verify the result using
            Accessibility on the unlocked display. Do not use shell or elevated permissions. If another task
            controls the display, leave it alone and report the constraint. Respect all approvals.
        """
        const val ISOLATION_INSTRUCTIONS = """
            This independent task has its own tools. Execute only this request. Other tasks are already handled separately.
            To open an app, load phone-use, find the installed app, call screens with operation open and kind virtual_display,
            then open its package on that display and verify it with screen_operation. Keep the preview collapsed.
            For HTTPS websites use screens with operation open and kind browser, then open the URI on the returned display.
            Use a virtual display owned by this conversation. Never use the physical phone screen or
            another conversation's windows. If a virtual display cannot be used, report the
            blocked step. Respect the usual approval and Android permission checks.
        """
    }
}
