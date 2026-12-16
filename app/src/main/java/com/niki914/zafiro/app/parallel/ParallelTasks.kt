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
    fun start(owner: Agent, text: String): Boolean = queue.start(owner, text)

    @MainThread
    fun stop(id: String) = queue.stop(id)

    @MainThread
    fun dismiss(id: String) = queue.dismiss(id)
}

internal class ParallelTaskQueue(
    private val scope: CoroutineScope,
    private val createAgent: () -> Agent,
) {
    private val tasks = MutableStateFlow<List<ParallelTask>>(emptyList())
    val state: StateFlow<List<ParallelTask>> = tasks.asStateFlow()
    private val active = mutableMapOf<String, Agent>()

    @MainThread
    fun start(owner: Agent, text: String): Boolean {
        val query = text.trim()
        if (query.isEmpty() || active.size >= MAX_ACTIVE) return false
        val id = UUID.randomUUID().toString()
        val agent = createAgent()
        agent.updateDraft { Draft(text = "$query\n\n$ISOLATION_INSTRUCTIONS") }
        active[id] = agent
        tasks.value += ParallelTask(
            id = id,
            title = query.lineSequence().first().take(100),
            status = "running",
            result = "",
            conversationId = null,
            owner = owner,
        )
        if (agent.stream("parallel_task") != TurnStart.Started) {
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
        val agent = active[id] ?: return
        if (agent.status.value is AgentState.Idle || task(id)?.status == "stopping") return
        update(id) { it.copy(status = "stopping") }
        agent.stop()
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
        active.remove(id)
        val finished = task(id)?.copy(status = status, result = result, conversationId = conversationId) ?: return
        if (status == "done" && result.isNotBlank()) {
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
        const val ISOLATION_INSTRUCTIONS = """
            This task runs in its own conversation. If Android UI interaction is required, use a
            virtual display owned by this conversation. Never use the physical phone screen or
            another conversation's windows. If a virtual display cannot be used, report the
            blocked step. Respect the usual approval and Android permission checks.
        """
    }
}
