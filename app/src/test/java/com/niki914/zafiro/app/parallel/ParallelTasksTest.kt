// Covers lane capacity, task-local cancellation, approval navigation, and completion order.
package com.niki914.zafiro.app.parallel

import com.niki914.zafiro.api.Agent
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
    @Test
    fun aSlowMediaPauseAndAnAppLaunchRunIndependently() = runTest {
        val media = CompletableDeferred<LocalResult>()
        val agents = mutableListOf<FakeAgent>()
        val owner = FakeAgent().apply { status.value = AgentState.Generating(null) }
        val queue = ParallelTaskQueue(backgroundScope, pause = { media.await() }) { FakeAgent().also(agents::add) }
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
        val queue = ParallelTaskQueue(backgroundScope, pause = { paused = true; LocalResult(true, "") }) { FakeAgent() }
        val owner = FakeAgent()
        repeat(2) { assertTrue(queue.start(owner, "Task $it")) }
        assertFalse(queue.startBatch(owner, listOf("Pause music", "Open Maps")))
        runCurrent()
        assertFalse(paused)
        assertEquals(2, queue.state.value.size)
    }

    @Test
    fun stoppingKeepsCapacityUntilTaskSettlesAndLeavesOtherAgentsRunning() = runTest {
        val agents = mutableListOf<FakeAgent>()
        val queue = ParallelTaskQueue(backgroundScope) { FakeAgent().also(agents::add) }
        val owner = FakeAgent()

        repeat(3) { assertTrue(queue.start(owner, "Task $it")) }
        assertFalse(queue.start(owner, "Fourth task"))
        val first = queue.state.value.first().id

        queue.stop(first)
        queue.stop(first)
        assertEquals(listOf(1, 0, 0), agents.map { it.stopCalls })
        assertEquals(0, owner.stopCalls)
        assertFalse(queue.start(owner, "Still full"))
        assertEquals("stopping", queue.state.value.first().status)

        agents.first().status.value = AgentState.Idle(TurnOutcome.Interrupted)
        runCurrent()

        assertEquals("cancelled", queue.state.value.single { it.id == first }.status)
        assertTrue(queue.start(owner, "Slot became available"))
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
        repeat(12) { index ->
            assertTrue(queue.start(owner, "Task $index"))
            agents.last().status.value = AgentState.Idle(TurnOutcome.Completed)
            runCurrent()
        }
        assertEquals(listOf("Long task") + (2..11).map { "Task $it" }, queue.state.value.map { it.title })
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
