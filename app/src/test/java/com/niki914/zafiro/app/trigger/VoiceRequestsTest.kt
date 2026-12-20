// 保护：并发语音请求不能覆盖新的回复或把更正交给另一轮。
package com.niki914.zafiro.app.trigger

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VoiceRequestsTest {
    @Test fun queuedHeadsetSpeechCannotInheritAnUnlockedTaskSink() = runTest {
        val queue = VoiceRequests()
        queue.enqueue("read my chat", restricted = true) { error("updated task while locked") }
        var isolated = false
        queue.start(backgroundScope) { _, _, locked, update ->
            isolated = locked && update == null
        }
        runCurrent()
        assertTrue(isolated)
    }

    @Test fun interruptionDoesNotBlockNewQuestionOrKillOldWork() = runTest {
        val q = VoiceRequests()
        val hold = CompletableDeferred<Unit>()
        val done = mutableListOf<String>()
        val spoken = mutableListOf<String>()
        q.start(backgroundScope) { text, ticket, _, _ ->
            if (text == "first") hold.await()
            done += text
            if (ticket == q.generation) spoken += text
        }
        assertTrue(q.enqueue("first"))
        runCurrent()
        q.interrupt()
        assertTrue(q.enqueue("second"))
        runCurrent()
        assertEquals(listOf("second"), done)
        assertTrue(q.busy)
        hold.complete(Unit)
        runCurrent()
        assertEquals(listOf("second", "first"), done)
        assertEquals(listOf("second"), spoken)
        assertFalse(q.busy)
    }

    @Test fun staleSlowQuestionDoesNotDelayMainResultAfterLatestAnswer() = runTest {
        val queue = VoiceRequests()
        val hold = CompletableDeferred<Unit>()
        queue.start(backgroundScope) { text, _, _, _ -> if (text == "old") hold.await() }
        queue.enqueue("old")
        runCurrent()
        queue.enqueue("new")
        runCurrent()
        assertTrue(queue.busy)
        assertFalse(queue.answering)
        assertEquals(0L, queue.interruptions)
        hold.complete(Unit)
    }

    @Test fun queuedCorrectionNeverTargetsASubsequentRun() = runTest {
        val queue = VoiceRequests()
        val accepted = mutableListOf<String>()
        var firstRunActive = true
        queue.enqueue("after seven") { firstRunActive && accepted.add(it) }
        firstRunActive = false
        queue.enqueue("read it") { accepted.add(it) }
        queue.start(backgroundScope) { text, _, _, update -> update?.invoke(text) }
        runCurrent()
        assertEquals(listOf("read it"), accepted)
    }

    @Test fun boundedWorkersAndQueue() = runTest {
        val q = VoiceRequests()
        val hold = CompletableDeferred<Unit>()
        var active = 0
        q.start(backgroundScope) { _, _, _, _ -> active++; hold.await(); active-- }
        runCurrent()
        repeat(11) { assertTrue(q.enqueue("item $it")) }
        assertFalse(q.enqueue("overflow"))
        runCurrent()
        assertEquals(3, active)
        hold.complete(Unit)
        runCurrent()
        assertFalse(q.busy)
    }

    @Test fun secondPassNeverDropsNegationOrTurnsSpeechIntoUnrequestedParallelAction() {
        assertEquals("не отправляй", refinedText("не отправляй", "Отправляй."))
        assertEquals("check", refinedText("check", "In parallel, check!"))
        assertEquals("Задача.", refinedText("задача", "Задача."))
        assertEquals("Зефир меш", stripWakeWord("Зефир меш"))
        assertEquals("проверь статус", parallelCommand("Параллельно, проверь статус"))
        assertEquals("check status", parallelCommand("In parallel: check status"))
        assertNull(parallelCommand("Не запускай параллельно"))
        assertNull(parallelCommand("что такое параллельно"))
    }

    @Test fun audioSegmentsResetAndNeverDecodeATruncatedTail() {
        val buffer = VoiceSegment(4)
        buffer.append(floatArrayOf(1f, 2f))
        buffer.append(floatArrayOf(3f, 4f, 5f))
        assertNull(buffer.take())
        buffer.append(floatArrayOf(6f, 7f))
        assertArrayEquals(floatArrayOf(6f, 7f), buffer.take(), 0f)
        assertNull(buffer.take())
    }
}
