// Covers lane capacity, task-local cancellation, approval navigation, and completion order.
package com.niki914.zafiro.app.parallel

import com.niki914.zafiro.api.Agent
import com.niki914.zafiro.chat.agentic.buildin.impl.TaskPlan
import com.niki914.zafiro.chat.agentic.buildin.impl.PoolCommand
import com.niki914.zafiro.api.Approver
import com.niki914.zafiro.api.TurnStart
import com.niki914.zafiro.api.model.AgentState
import com.niki914.zafiro.api.model.ApprovalDecision
import com.niki914.zafiro.api.model.ApprovalRequest
import com.niki914.zafiro.api.model.ContextUsage
import com.niki914.zafiro.api.model.Conversation
import com.niki914.zafiro.api.model.ConversationId
import com.niki914.zafiro.api.model.Draft
import com.niki914.zafiro.api.model.TurnOutcome
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ParallelTasksTest {
    @Test fun playerStaysResponsiveAtThreeRunningAgentsAndKeysRemainOrdered() = runTest {
        val owner = FakeAgent()
        val keys = mutableListOf<PlayerAction>()
        val pending = CompletableDeferred<LocalResult>()
        val queue = ParallelTaskQueue(backgroundScope, media = { keys.add(it); pending.await() }) { FakeAgent() }
        repeat(3) { queue.start(owner, "Task $it") }
        queue.start(owner, "Следующий трек")
        queue.start(owner, "Предыдущий трек")
        runCurrent()
        assertEquals(listOf(PlayerAction.Next), keys)
        pending.complete(LocalResult(true, "sent"))
        runCurrent()
        assertEquals(listOf(PlayerAction.Next, PlayerAction.Previous), keys)
        assertEquals(3, queue.state.value.count { it.status == "running" })
    }

    @Test
    fun aSlowMediaPauseAndAnAppLaunchRunIndependently() = runTest {
        val media = CompletableDeferred<LocalResult>()
        val agents = mutableListOf<FakeAgent>()
        val owner = FakeAgent().apply { status.value = AgentState.Generating(null) }
        val queue = ParallelTaskQueue(backgroundScope, media = { media.await() }) { FakeAgent().also(agents::add) }
        val route = TaskRouting.route("останови музыку и включи приложени вкусвилл", true) as TaskRoute.Parallel
        assertTrue(queue.startBatch(owner, route.requests))
        runCurrent()
        assertEquals(2, queue.state.value.count { it.status == "running" })
        val launch = agents.single()
        assertTrue(launch.draft.value.text.startsWith("Открой приложение ВкусВилл"))
        assertTrue(launch.draft.value.text.contains("screen phone"))
        assertFalse(launch.draft.value.text.contains("Never use the physical phone screen"))
        media.complete(LocalResult(false, "unconfirmed"))
        runCurrent()
        assertEquals("running", queue.state.value.single { it.title.contains("ВкусВилл") }.status)
        launch.status.value = AgentState.Idle(TurnOutcome.Completed, "launched")
        runCurrent()
        assertEquals(listOf("failed", "done"), queue.state.value.map { it.status })
        assertEquals(0, owner.stopCalls)
        assertEquals(0, launch.stopCalls)
    }

    @Test
    fun insufficientCapacityDoesNotPartiallyDispatchThePair() = runTest {
        var paused = false
        val queue = ParallelTaskQueue(backgroundScope, media = { paused = true; LocalResult(true, "") }) { FakeAgent() }
        val owner = FakeAgent()
        repeat(TASK_CAPACITY - 1) { assertTrue(queue.start(owner, "Task $it")) }
        assertFalse(queue.startBatch(owner, listOf("Pause music", "Open Maps")))
        runCurrent()
        assertFalse(paused)
        assertEquals(TASK_CAPACITY - 1, queue.state.value.size)
    }

    @Test
    fun stoppingKeepsCapacityUntilTaskSettlesAndLeavesOtherAgentsRunning() = runTest {
        val agents = mutableListOf<FakeAgent>()
        val queue = ParallelTaskQueue(backgroundScope) { FakeAgent().also(agents::add) }
        val owner = FakeAgent()

        repeat(3) { assertTrue(queue.start(owner, "Task $it")) }
        assertTrue(queue.start(owner, "Fourth task"))
        assertEquals("queued", queue.state.value.last().status)
        val first = queue.state.value.first().id

        queue.stop(first)
        queue.stop(first)
        assertEquals(listOf(1, 0, 0), agents.map { it.stopCalls })
        assertEquals(0, owner.stopCalls)
        assertEquals(3, agents.size)
        assertEquals("stopping", queue.state.value.first().status)

        agents.first().status.value = AgentState.Idle(TurnOutcome.Interrupted)
        runCurrent()

        assertEquals("cancelled", queue.state.value.single { it.id == first }.status)
        assertEquals(4, agents.size)
        assertTrue(agents.last().draft.value.text.startsWith("Fourth task"))
    }

    @Test
    fun approvalRetainsBranchIdAndFinalResultReplacesApproval() = runTest {
        val agent = FakeAgent()
        val owner = FakeAgent()
        val queue = ParallelTaskQueue(backgroundScope) { agent }
        assertTrue(queue.start(owner, "Visible task"))
        assertTrue(agent.draft.value.text.contains("Never use the physical phone screen"))
        agent.conversation.value = Conversation(id = ConversationId("task-branch"))
        agent.status.value = AgentState.WaitingApproval(ApprovalRequest.ScreenControlConsent)
        runCurrent()

        val pending = queue.state.value.single()
        assertEquals("approval", pending.status)
        assertEquals("task-branch", pending.conversationId)
        queue.dismiss(pending.id)
        assertEquals(pending, queue.state.value.single())

        agent.status.value = AgentState.Idle(TurnOutcome.Completed, "finished")
        runCurrent()
        val done = queue.state.value.single()
        assertEquals("done", done.status)
        assertEquals("finished", done.result)
        assertEquals("task-branch", done.conversationId)
        queue.dismiss(done.id)
        assertTrue(queue.state.value.isEmpty())
    }

    @Test
    fun resultEvictionDoesNotRemoveRunningTasks() = runTest {
        val agents = mutableListOf<FakeAgent>()
        val queue = ParallelTaskQueue(backgroundScope) { FakeAgent().also(agents::add) }
        val owner = FakeAgent()
        assertTrue(queue.start(owner, "Long task"))
        repeat(17) { index ->
            assertTrue(queue.start(owner, "Task $index"))
            agents.last().status.value = AgentState.Idle(TurnOutcome.Completed)
            runCurrent()
        }
        assertEquals(listOf("Long task") + (2..16).map { "Task $it" }, queue.state.value.map { it.title })
    }

    @Test fun modelPrioritiesApplyBeforeStartAndReorderingCannotCrossChats() = runTest {
        val agents = mutableListOf<FakeAgent>()
        val queue = ParallelTaskQueue(backgroundScope) { FakeAgent().also(agents::add) }
        val owner = FakeAgent()
        val other = FakeAgent()
        val plans = listOf("A" to 1, "B" to 7, "C" to 8, "D" to 7, "E" to 2, "F" to 1)
        queue.command(owner, PoolCommand("submit", jobs = plans.map { TaskPlan(it.first, it.second) }))
        assertEquals(listOf("C","B","D"), agents.map { it.draft.value.text.lineSequence().first() })
        val low = queue.state.value.single { it.title == "A" }.id
        assertEquals("NOT_FOUND", queue.command(other, PoolCommand("cancel", low)).code)
        assertEquals("[]", queue.command(other, PoolCommand("list")).payload)
        queue.command(owner, PoolCommand("reprioritize", low, 9))
        val removed = queue.state.value.single { it.title == "E" }.id
        queue.command(owner, PoolCommand("cancel", removed))
        agents.first().status.value = AgentState.Idle(TurnOutcome.Completed)
        runCurrent()
        assertEquals("A", agents.last().draft.value.text.lineSequence().first())
        assertEquals("cancelled", queue.state.value.single { it.id == removed }.status)
        assertEquals("NOT_WAITING", queue.command(owner, PoolCommand("reprioritize", low, 2)).code)
        assertEquals("DUPLICATE", queue.command(owner, PoolCommand("submit", jobs = listOf(TaskPlan("A", 1)))).code)
    }

    @Test fun delegatedTextCannotTriggerNativeMediaOrPhysicalScreenShortcuts() = runTest {
        val agents = mutableListOf<FakeAgent>()
        val queue = ParallelTaskQueue(backgroundScope, media = { error("media key") }) { FakeAgent().also(agents::add) }
        queue.command(FakeAgent(), PoolCommand("submit", jobs = listOf(TaskPlan("Pause music", 7), TaskPlan("Open Maps", 1))))
        assertEquals(2, agents.size)
        assertTrue(agents.all { it.draft.value.text.contains("Never use the physical phone screen") })
    }

    private class FakeAgent : Agent {
        override val conversation = MutableStateFlow(Conversation())
        override val contextUsage = MutableStateFlow<ContextUsage?>(null)
        override val status = MutableStateFlow<AgentState>(AgentState.Idle())
        override val draft = MutableStateFlow(Draft())
        var stopCalls = 0
            private set

        override fun updateDraft(transform: (Draft) -> Draft) {
            draft.value = transform(draft.value)
        }

        override fun clearDraft() {
            draft.value = Draft()
        }

        override fun stream(): TurnStart {
            status.value = AgentState.Generating(null)
            return TurnStart.Started
        }

        override suspend fun load(id: ConversationId) = Unit
        override fun discard() = Unit
        override fun release() = Unit
        override fun bindConfig(configId: String) = Unit

        override fun stop() {
            stopCalls++
            status.value = AgentState.Stopping
        }

        override fun addApprover(approver: Approver) = Unit
        override fun removeApprover(approver: Approver) = Unit
        override suspend fun decideApproval(request: ApprovalRequest) = ApprovalDecision.Abstain
    }
}
