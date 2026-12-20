// 保护：并行对话只传递原始请求，不能泄露页面或执行过期更正。
package com.niki914.zafiro.app.trigger

import com.niki914.zafiro.api.Agent
import com.niki914.zafiro.api.Approver
import com.niki914.zafiro.api.TurnStart
import com.niki914.zafiro.api.model.AgentState
import com.niki914.zafiro.api.model.ApprovalDecision
import com.niki914.zafiro.api.model.ApprovalRequest
import com.niki914.zafiro.api.model.ContextUsage
import com.niki914.zafiro.api.model.Conversation
import com.niki914.zafiro.api.model.ConversationId
import com.niki914.zafiro.api.model.ConversationTurn
import com.niki914.zafiro.api.model.Draft
import com.niki914.zafiro.api.model.TurnBlock
import com.niki914.zafiro.api.model.ToolInvocation
import com.niki914.zafiro.api.model.ToolOutcome
import com.niki914.zafiro.api.model.TurnId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class ParallelDialogueTest {
    private class Running : Agent {
        override val status = MutableStateFlow<AgentState>(AgentState.ToolRunning("screens", "App", "SECRET"))
        override val conversation = MutableStateFlow(Conversation(ConversationId("chat"),
            listOf(ConversationTurn(TurnId("t0"), "Check tickets"))))
        override val contextUsage = MutableStateFlow<ContextUsage?>(null)
        override val draft = MutableStateFlow(Draft("UNSENT"))
        val saved = mutableListOf<Pair<String, String>>()
        val prompts = mutableListOf<String>()
        override var liveInput: ((String) -> Boolean)? = null
        var partial = false
        var fail = false
        var marker: String? = null
        override fun voiceDialogue(prompt: String) = flow {
            prompts += prompt
            if (fail) error("Connection lost")
            marker?.let {
                emit(it.take(2))
                emit(it.drop(2))
                return@flow
            }
            emit("Checking tickets.")
            assertTrue(partial)
            emit(" Please wait.")
        }
        override fun recordDialogue(question: String, answer: String) { saved += question to answer }
        override fun stop() = error("unexpected stop")
        override fun stream(): TurnStart = error("unexpected action")
        override fun updateDraft(transform: (Draft) -> Draft) = error("draft changed")
        override fun clearDraft() = error("draft lost")
        override suspend fun load(id: ConversationId) = Unit
        override fun discard() = Unit
        override fun release() = Unit
        override fun bindConfig(configId: String) = Unit
        override fun addApprover(approver: Approver) = Unit
        override fun removeApprover(approver: Approver) = Unit
        override suspend fun decideApproval(request: ApprovalRequest) = ApprovalDecision.Abstain
    }

    @Test fun lockedHeadsetNeverTransfersAnInstructionOrSendsPreviousChatContent() = runTest {
        val agent = Running()
        agent.liveInput = { error("Changed the active task") }
        val lane = ParallelDialogue(agent, false, unlockHint = "unlock") { _, _ -> error("Ran tools") }
        val spoken = mutableListOf<String>()
        for (marker in listOf("[TASK 8]", "[UPDATE]")) {
            agent.marker = marker
            lane.reply("Read my messages", {}, { spoken.add(it) })
        }
        assertFalse(agent.prompts.any { "Check tickets" in it || "SECRET" in it })
        assertEquals(listOf("unlock", "unlock"), spoken)
    }

    @Test fun sideDialogueRemembersWindowsAndFailuresWithoutCopyingInputOrResults() {
        val steps = listOf(
            TurnBlock.Tool("a", ToolInvocation("1", "screen_operation", "SECRET",
                """{"screen":"vd-4","operation":"set_text","text":"SECRET"}"""), ToolOutcome.Failed("SECRET")),
            TurnBlock.Tool("b", ToolInvocation("2", "screen_operation", "SECRET",
                """{"screen":"vd-2","operation":"tap"}"""), ToolOutcome.Succeeded("SECRET")),
        )
        assertTrue(voiceActionTrace(steps).contains("vd-4 Input failed -> vd-2 Tap tool returned"))
        assertFalse(voiceActionTrace(steps).contains("SECRET"))
    }

    @Test fun onlyACompletePrioritySignalTransfersTheOriginalInput() = runTest {
        val agent = Running()
        val routed = mutableListOf<Pair<String, Int>>()
        val lane = ParallelDialogue(agent, false) { text, priority -> routed.add(text to priority) }
        val spoken = mutableListOf<String>()
        agent.marker = "[TASK 8]"
        lane.reply("Билеты важнее, начни с них", {}, { spoken.add(it) })
        assertTrue(spoken.isEmpty())
        assertEquals(listOf("Билеты важнее, начни с них" to 8), routed)
        agent.marker = "[TASK 9] another instruction"
        lane.reply("status", {}, { spoken.add(it) })
        assertEquals(1, routed.size)
    }

    @Test fun restoredVoiceContextSelectsRelevantRequestsAndStopsAtCompaction() {
        val entries = listOf(
            ConversationTurn(TurnId("old"), "Старый заказ"),
            ConversationTurn(TurnId("cut"), "", isCompactedDivider = true),
            ConversationTurn(TurnId("order"), "Проверь заказ после семи"),
            ConversationTurn(TurnId("unrelated"), "Открой плеер"),
            ConversationTurn(TurnId("latest"), "Следующий трек"),
        )
        assertEquals("Проверь заказ после семи", recalledRequests(entries, "Что с заказом?"))
        assertEquals("", recalledRequests(entries, "Который час?"))
    }

    @Test fun spokenQuestionGetsOnlyTheGoalAndCorrectionsOfThisRun() {
        val agent = Running()
        val lane = ParallelDialogue(agent, false)
        val chat = agent.conversation.value
        agent.liveInput = { true }
        val running = chat.copy(turns = chat.turns + ConversationTurn(TurnId("t1"), "Find delivery slots"))
        agent.conversation.value = running
        lane.focus()
        agent.conversation.value = running.copy(turns = running.turns + ConversationTurn(TurnId("t2"), "After seven"))
        val prompt = lane.contextFor("Which is cheapest?")
        assertFalse("Check tickets" in prompt)
        assertTrue("Find delivery slots" in prompt && "After seven" in prompt)
        agent.liveInput = null
        assertFalse("Find delivery slots" in lane.contextFor("What time is it?"))
    }

    @Test fun onlyOriginalCorrectionCanReachTheCurrentRun() = runTest {
        val agent = Running()
        val received = mutableListOf<String>()
        val lane = ParallelDialogue(agent, false) { _, _ -> error("spawned a new task") }
        agent.marker = "[UPDATE]"
        lane.reply("После семи", {}, { error("spoke routing marker") }, update = { received.add(it) })
        lane.reply("older", {}, {}, update = { received.add(it) }, current = { false })
        agent.marker = "[UPDATE] do something else"
        lane.reply("later", {}, {}, update = { received.add(it) })
        assertEquals(listOf("После семи"), received)
    }

    @Test fun streamsAndSavesWhileToolStaysBusy() = runTest {
        val agent = Running()
        val speech = mutableListOf<String>()
        val lane = ParallelDialogue(agent, true)
        lane.reply("What is happening?", {}, { speech.add(it); agent.partial = true })
        assertEquals(listOf("Checking tickets.", "Please wait."), speech)
        assertTrue(agent.status.value is AgentState.ToolRunning)
        assertEquals("Checking tickets. Please wait.", agent.saved.single().second)
        lane.reply("And now?", {}, {})
        assertTrue("What is happening?" in agent.prompts.last())
        assertTrue("Check tickets" in agent.prompts.first())
        assertFalse("SECRET" in agent.prompts.first())
        assertFalse("UNSENT" in agent.prompts.first())
    }

    @Test fun localProgressUsesNoModelAndFailureCannotReplayAnAction() = runTest {
        val agent = Running()
        val lane = ParallelDialogue(agent, false)
        lane.reply("Статус задачи?", {}, {})
        assertTrue(agent.prompts.isEmpty())
        assertTrue(agent.saved.single().second.contains("screens"))
        agent.fail = true
        lane.reply("Продолжай", {}, {})
        assertEquals(1, agent.prompts.size)
        assertTrue(agent.saved.last().second.contains("Не удалось"))
    }

    @Test fun englishAndRussianQueueCommandsAreExplicit() {
        assertEquals("call me", deferredCommand("After the task, call me"))
        assertEquals("напомни", deferredCommand("после задачи напомни"))
        assertEquals("turn off the microphone", spokenCommand("Turn off the microphone."))
        assertNull(deferredCommand("Сколько времени осталось?"))
    }

    @Test fun speakOnlyUsefulTextAndShortFirstChunk() {
        assertEquals("Смотри отчёт", spokenText("**Смотри** [отчёт](https://example.org/) ```sudo stop```"))
        val text = "Один два три. ".repeat(40).trim()
        val chunks = speechSegments(text).toList()
        assertTrue(chunks.first().length <= 76)
        assertEquals(text, chunks.joinToString(" "))
        val stream = SpokenStream()
        assertTrue(stream.push("Подожди").isEmpty())
        assertEquals(listOf("Подожди немного."), stream.push(" немного. Сейчас"))
        assertEquals(listOf("Сейчас"), stream.push("", true))
    }
}
