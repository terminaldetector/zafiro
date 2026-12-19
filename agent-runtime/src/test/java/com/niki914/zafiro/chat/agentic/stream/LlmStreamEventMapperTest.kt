// 保护：并发会话和用户中途更正时，文本增量、思考块与重试状态彼此隔离。
package com.niki914.zafiro.chat.agentic.stream

import com.niki914.okia.error.LLMError
import com.niki914.okia.event.StopCause
import com.niki914.okia.event.TurnEvent
import com.niki914.okia.message.AssistantMessage
import com.niki914.okia.message.ContentBlock
import com.niki914.okia.message.StopReason
import com.niki914.okia.message.ToolCallOutcome
import com.niki914.zafiro.chat.LlmErrorCode
import com.niki914.zafiro.chat.LlmStreamEvent
import com.niki914.zafiro.chat.util.SilentLoggerRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import com.niki914.okia.error.LLMErrorCode as OkiaLLMErrorCode

class LlmStreamEventMapperTest {

    @get:Rule
    val silentLogger = SilentLoggerRule()

    private val mapper = LlmStreamEventMapper()

    @Test
    fun interleavedWorkerDoesNotRepeatMainReplyPrefix() {
        val worker = LlmStreamEventMapper()
        mapper.map(TurnEvent.TextStarted(0, assistantPartial("Main")), 0L)
        worker.map(TurnEvent.TextStarted(0, assistantPartial("Other")), 0L)
        val next = mapper.map(
            TurnEvent.TextDelta(0, " reply", assistantPartial("Main reply")), 0L,
        ) as LlmStreamEvent.TextDelta
        assertEquals(" reply", next.delta)
    }

    @Test
    fun cancellingWorkerDoesNotEndMainReasoning() {
        val worker = LlmStreamEventMapper()
        mapper.map(TurnEvent.ThinkingStarted(0, thinkingPartial("main")), 0L)
        worker.map(TurnEvent.ThinkingStarted(0, thinkingPartial("worker")), 0L)
        val abort = TurnEvent.TurnAborted(AssistantMessage(emptyList()), StopCause.UserStop)
        assertEquals(LlmStreamEvent.ThinkingEnded(0, "worker"), worker.map(abort, 0L))
        assertEquals(LlmStreamEvent.ThinkingEnded(0, "main"), mapper.map(abort, 0L))
    }

    @Test
    fun correctionStartsFreshEvenWhenNewReplySharesOriginalPrefix() {
        mapper.map(TurnEvent.TextStarted(0, assistantPartial("After ")), 0L)
        val update = mapper.map(TurnEvent.UserUpdate("Only after seven"), 0L)
        val next = mapper.map(
            TurnEvent.TextDelta(0, "After seven", assistantPartial("After seven")), 0L,
        ) as LlmStreamEvent.TextDelta
        assertEquals(LlmStreamEvent.UserUpdate("Only after seven"), update)
        assertEquals("After seven", next.delta)
    }

    @Test
    fun `TurnStarted maps to RoundStarted`() {
        val result = mapper.map(
            TurnEvent.TurnStarted("hello"),
            startedAtMs = 0L,
        )
        assertEquals(LlmStreamEvent.RoundStarted, result)
    }

    @Test
    fun `TextDelta maps with delta and cumulative fullText from partial`() {
        mapper.map(
            TurnEvent.TextStarted(0, AssistantMessage(content = listOf(ContentBlock.Text("he")))),
            startedAtMs = 0L,
        )
        val partial = AssistantMessage(content = listOf(ContentBlock.Text("helo")))
        val startedAtMs = System.currentTimeMillis() - 500L
        val result = mapper.map(
            TurnEvent.TextDelta(index = 0, delta = "lo", partial = partial),
            startedAtMs = startedAtMs,
        )
        val delta = result as LlmStreamEvent.TextDelta
        assertEquals("lo", delta.delta)
        assertEquals("helo", delta.fullText)
        // WHY: wall-clock timing has ms jitter around 500ms (~8 chars/s), so assert a tolerance range.
        assertTrue(delta.charsPerSecond!! in 7.9f..8.1f)
    }

    @Test
    fun `TextStarted maps to full delta and following deltas are incremental`() {
        // WHY: OKIA delivers the first text chunk in TextStarted without a delta field, so Mapper emits full partial as delta.
        val started = mapper.map(
            TurnEvent.TextStarted(0, AssistantMessage(listOf(ContentBlock.Text("你好")))),
            0L,
        ) as LlmStreamEvent.TextDelta
        assertEquals("你好", started.delta)
        assertEquals("你好", started.fullText)

        val next = mapper.map(
            TurnEvent.TextDelta(
                0,
                "！有什么",
                AssistantMessage(listOf(ContentBlock.Text("你好！有什么")))
            ),
            0L,
        ) as LlmStreamEvent.TextDelta
        assertEquals("！有什么", next.delta)
        assertEquals("你好！有什么", next.fullText)

        val accumulated = started.delta + next.delta
        assertEquals(next.fullText, accumulated)
    }

    @Test
    fun `TextStarted marks segment start for downstream pacer reset`() {
        val result = mapper.map(
            TurnEvent.TextStarted(0, AssistantMessage(listOf(ContentBlock.Text("hi")))),
            0L,
        ) as LlmStreamEvent.TextDelta
        assertTrue(result.isSegmentStart)

        val next = mapper.map(
            TurnEvent.TextDelta(0, "!", AssistantMessage(listOf(ContentBlock.Text("hi!")))),
            0L,
        ) as LlmStreamEvent.TextDelta
        assertFalse(next.isSegmentStart)
    }

    @Test
    fun `TextEnded resets accumulation for next block`() {
        mapper.map(
            TurnEvent.TextStarted(0, AssistantMessage(listOf(ContentBlock.Text("first")))),
            0L,
        )
        assertNull(
            mapper.map(
                TurnEvent.TextEnded(
                    0,
                    "first",
                    AssistantMessage(emptyList())
                ), 0L
            )
        )

        val next = mapper.map(
            TurnEvent.TextStarted(0, AssistantMessage(listOf(ContentBlock.Text("second")))),
            0L,
        ) as LlmStreamEvent.TextDelta
        assertEquals("second", next.delta)
    }

    @Test
    fun `TurnCompleted resets accumulation across turns`() {
        mapper.map(
            TurnEvent.TextStarted(0, AssistantMessage(listOf(ContentBlock.Text("answer1")))),
            0L,
        )
        mapper.map(
            TurnEvent.TurnCompleted(AssistantMessage(listOf(ContentBlock.Text("answer1")))),
            0L,
        )

        val next = mapper.map(
            TurnEvent.TextStarted(0, AssistantMessage(listOf(ContentBlock.Text("answer2")))),
            0L,
        ) as LlmStreamEvent.TextDelta
        assertEquals("answer2", next.delta)
        assertEquals("answer2", next.fullText)
    }

    @Test
    fun `ToolRunning maps with tool call identity`() {
        val call = ContentBlock.ToolCall(id = "c1", name = "search", argumentsJson = "{}")
        val result = mapper.map(
            TurnEvent.ToolRunning(0, call, AssistantMessage(emptyList())),
            0L,
        )
        val running = result as LlmStreamEvent.ToolRunning
        assertEquals("c1", running.call.callId)
        assertEquals("search", running.call.name)
    }

    @Test
    fun `ToolSucceeded outcome Success maps to ToolSucceeded`() {
        val call = ContentBlock.ToolCall(id = "c1", name = "search", argumentsJson = "{}")
        val result = mapper.map(
            TurnEvent.ToolSucceeded(
                0,
                call,
                ToolCallOutcome.Success("payload"),
                AssistantMessage(emptyList())
            ),
            0L,
        )
        val succeeded = result as LlmStreamEvent.ToolSucceeded
        assertEquals("payload", succeeded.outputText)
    }

    @Test
    fun `ToolSucceeded outcome Intercepted without error maps to ToolSucceeded`() {
        val call = ContentBlock.ToolCall(id = "c1", name = "search", argumentsJson = "{}")
        val result = mapper.map(
            TurnEvent.ToolSucceeded(
                0,
                call,
                ToolCallOutcome.Intercepted("cached", "payload"),
                AssistantMessage(emptyList())
            ),
            0L,
        )
        assertEquals(LlmStreamEvent.ToolSucceeded::class, result!!::class)
    }

    @Test
    fun `ToolSucceeded outcome Intercepted with error maps to ToolFailed`() {
        val call = ContentBlock.ToolCall(id = "c1", name = "search", argumentsJson = "{}")
        val result = mapper.map(
            TurnEvent.ToolSucceeded(
                0,
                call,
                ToolCallOutcome.Intercepted("denied", isError = true),
                AssistantMessage(emptyList())
            ),
            0L,
        )
        val failed = result as LlmStreamEvent.ToolFailed
        assertEquals("denied", failed.message)
    }

    @Test
    fun `ToolSucceeded outcome Failure maps to ToolFailed`() {
        val call = ContentBlock.ToolCall(id = "c1", name = "search", argumentsJson = "{}")
        val result = mapper.map(
            TurnEvent.ToolSucceeded(
                0,
                call,
                ToolCallOutcome.Failure("boom", "detail"),
                AssistantMessage(emptyList())
            ),
            0L,
        )
        val failed = result as LlmStreamEvent.ToolFailed
        assertEquals("boom", failed.message)
        assertEquals("detail", failed.resultText)
    }

    @Test
    fun `ToolFailed maps message from outcome`() {
        val call = ContentBlock.ToolCall(id = "c1", name = "search", argumentsJson = "{}")
        val result = mapper.map(
            TurnEvent.ToolFailed(
                0,
                call,
                ToolCallOutcome.Failure("failed"),
                AssistantMessage(emptyList())
            ),
            0L,
        )
        assertEquals("failed", (result as LlmStreamEvent.ToolFailed).message)
    }

    @Test
    fun `ToolCallStarted maps to ToolPending and other intent events are dropped`() {
        val partial = AssistantMessage(emptyList())
        val call = ContentBlock.ToolCall("c", "t", "{}")

        val started = mapper.map(
            TurnEvent.ToolCallStarted(0, partial, callId = "c1", toolName = "terminal"),
            0L,
        )
        val pending = started as LlmStreamEvent.ToolPending
        assertEquals("c1", pending.call.callId)
        assertEquals("terminal", pending.call.name)

        val dropped = listOf(
            TurnEvent.ToolCallDelta(0, "{}", partial),
            TurnEvent.ToolCallReady(0, call, partial),
        )
        dropped.forEach {
            assertNull(mapper.map(it, 0L))
        }
    }

    @Test
    fun `RetryScheduled maps to Retrying event`() {
        val result = mapper.map(
            TurnEvent.RetryScheduled(1, 3, 100L, "rate limit"),
            0L,
        )
        val mapped = result as LlmStreamEvent.Retrying
        assertEquals(1, mapped.attempt)
        assertEquals(3, mapped.maxAttempts)
        assertEquals(100L, mapped.delayMs)
        assertEquals("rate limit", mapped.reason)
    }

    @Test
    fun `TurnFailed with RetryExhausted carries scheduled attempts`() {
        // WHY: attempts is counted from structured RetryScheduled events rather than parsed from error text.
        mapper.map(TurnEvent.TurnStarted("q"), 0L)
        mapper.map(TurnEvent.RetryScheduled(1, 3, 100L, "transport"), 0L)
        mapper.map(TurnEvent.RetryScheduled(2, 3, 100L, "transport"), 0L)
        mapper.map(TurnEvent.RetryScheduled(3, 3, 100L, "transport"), 0L)
        val error = LLMError(OkiaLLMErrorCode.RetryExhausted, "retry exhausted (Transport)")
        val result = mapper.map(
            TurnEvent.TurnFailed(AssistantMessage(emptyList()), error),
            0L,
        )
        val mapped = result as LlmStreamEvent.Error
        assertEquals(LlmErrorCode.RetryExhausted, mapped.code)
        assertEquals(3, mapped.attempts)
    }

    @Test
    fun `TurnFailed without retries has null attempts`() {
        val error = LLMError(OkiaLLMErrorCode.Transport, "connection reset")
        val result = mapper.map(
            TurnEvent.TurnFailed(AssistantMessage(emptyList()), error),
            0L,
        )
        assertNull((result as LlmStreamEvent.Error).attempts)
    }

    @Test
    fun `RetryScheduled resets text accumulation`() {
        val partial = assistantPartial("hello world")
        mapper.map(TurnEvent.TextStarted(0, partial), 0L)

        mapper.map(TurnEvent.RetryScheduled(1, 3, 100L, "x"), 0L)

        val replay = mapper.map(
            TurnEvent.TextStarted(0, assistantPartial("fresh text")),
            0L,
        ) as LlmStreamEvent.TextDelta
        assertEquals("fresh text", replay.delta)
    }

    private fun assistantPartial(text: String) =
        AssistantMessage(content = listOf(ContentBlock.Text(text)))

    private fun thinkingPartial(text: String) =
        AssistantMessage(content = listOf(ContentBlock.Thinking(text)))

    @Test
    fun `ThinkingStarted maps to ThinkingStarted with fresh id and full text`() {
        mapper.map(TurnEvent.TurnStarted("q"), 0L)
        val result = mapper.map(
            TurnEvent.ThinkingStarted(1, thinkingPartial("deep think")),
            0L,
        )
        assertEquals(LlmStreamEvent.ThinkingStarted(0, "deep think"), result)
    }

    @Test
    fun `ThinkingDelta re-emits ThinkingStarted with same id and updated full text`() {
        mapper.map(TurnEvent.TurnStarted("q"), 0L)
        mapper.map(
            TurnEvent.ThinkingStarted(1, thinkingPartial("dee")),
            0L,
        )
        val result = mapper.map(
            TurnEvent.ThinkingDelta(1, "p", thinkingPartial("deep think")),
            0L,
        )
        assertEquals(LlmStreamEvent.ThinkingStarted(0, "deep think"), result)
    }

    @Test
    fun `ThinkingEnded maps to ThinkingEnded with final content`() {
        mapper.map(TurnEvent.TurnStarted("q"), 0L)
        mapper.map(
            TurnEvent.ThinkingStarted(1, thinkingPartial("deep think")),
            0L,
        )
        val result = mapper.map(
            TurnEvent.ThinkingEnded(1, "deep think", thinkingPartial("deep think")),
            0L,
        )
        assertEquals(LlmStreamEvent.ThinkingEnded(0, "deep think"), result)
    }

    @Test
    fun `New round reusing same index gets a distinct id (no merge across tool rounds)`() {
        mapper.map(TurnEvent.TurnStarted("q"), 0L)
        val first = mapper.map(
            TurnEvent.ThinkingStarted(0, thinkingPartial("first block")),
            0L,
        )
        mapper.map(
            TurnEvent.ThinkingEnded(0, "first block", thinkingPartial("first block")),
            0L,
        )
        // WHY: StreamState resets block index to 0 after a tool round, so Mapper assigns a fresh monotonic id.
        val second = mapper.map(
            TurnEvent.ThinkingStarted(0, thinkingPartial("second block")),
            0L,
        )
        assertEquals(LlmStreamEvent.ThinkingStarted(0, "first block"), first)
        assertEquals(LlmStreamEvent.ThinkingStarted(1, "second block"), second)
    }

    @Test
    fun `Thinking with blank text produces no event`() {
        mapper.map(TurnEvent.TurnStarted("q"), 0L)
        assertNull(
            mapper.map(
                TurnEvent.ThinkingStarted(0, thinkingPartial("")),
                0L,
            )
        )
        assertNull(
            mapper.map(
                TurnEvent.ThinkingDelta(0, "", thinkingPartial("  ")),
                0L,
            )
        )
        assertNull(
            mapper.map(
                TurnEvent.ThinkingEnded(0, "", thinkingPartial("")),
                0L,
            )
        )
    }

    @Test
    fun `TurnAborted with active thinking maps to ThinkingEnded (interrupted counts as done)`() {
        mapper.map(TurnEvent.TurnStarted("q"), 0L)
        mapper.map(
            TurnEvent.ThinkingStarted(3, thinkingPartial("half thought")),
            0L,
        )
        val result = mapper.map(
            TurnEvent.TurnAborted(AssistantMessage(emptyList()), StopCause.UserStop),
            0L,
        )
        assertEquals(LlmStreamEvent.ThinkingEnded(0, "half thought"), result)
    }

    @Test
    fun `TurnAborted without active thinking stays null`() {
        val result = mapper.map(
            TurnEvent.TurnAborted(AssistantMessage(emptyList()), StopCause.UserStop),
            0L,
        )
        assertNull(result)
    }

    @Test
    fun `TurnCompleted maps to Completed terminal marker`() {
        val result = mapper.map(
            TurnEvent.TurnCompleted(AssistantMessage(content = listOf(ContentBlock.Text("answer")))),
            0L,
        )
        assertEquals(LlmStreamEvent.Completed, result)
    }

    @Test
    fun `TurnCompleted with Length maps to OutputTruncated error`() {
        val result = mapper.map(
            TurnEvent.TurnCompleted(
                AssistantMessage(
                    content = listOf(ContentBlock.Text("cut off mid-sen")),
                    stopReason = StopReason.Length,
                )
            ),
            0L,
        )
        val mapped = result as LlmStreamEvent.Error
        assertNull(mapped.message)
        assertEquals(LlmErrorCode.OutputTruncated, mapped.code)
    }

    @Test
    fun `TurnFailed maps to Error with mapped code`() {
        val error = LLMError(OkiaLLMErrorCode.Transport, "boom")
        val result = mapper.map(
            TurnEvent.TurnFailed(AssistantMessage(emptyList()), error),
            0L,
        )
        val mapped = result as LlmStreamEvent.Error
        assertEquals("boom", mapped.message)
        assertEquals(LlmErrorCode.Transport, mapped.code)
    }

    @Test
    fun `TurnFailed maps Auth to LlmErrorCode Auth`() {
        val error = LLMError(OkiaLLMErrorCode.Auth, "invalid key")
        val result = mapper.map(
            TurnEvent.TurnFailed(AssistantMessage(emptyList()), error),
            0L,
        )
        assertEquals(LlmErrorCode.Auth, (result as LlmStreamEvent.Error).code)
    }

    @Test
    fun `TurnFailed maps ContextOverflow to Parse`() {
        val error = LLMError(OkiaLLMErrorCode.ContextOverflow, "context too long")
        val result = mapper.map(
            TurnEvent.TurnFailed(AssistantMessage(emptyList()), error),
            0L,
        )
        assertEquals(LlmErrorCode.Parse, (result as LlmStreamEvent.Error).code)
    }

    @Test
    fun `TurnFailed with blank message yields null message`() {
        // WHY: fallback copy belongs to the UI/Service layer; Mapper emits null for blank error messages.
        val error = LLMError(OkiaLLMErrorCode.Auth, " ")
        val result = mapper.map(
            TurnEvent.TurnFailed(AssistantMessage(emptyList()), error),
            0L,
        )
        assertNull((result as LlmStreamEvent.Error).message)
    }

    @Test
    fun `TurnFailed with blank message and statusCode carries HTTP status message`() {
        val error = LLMError(OkiaLLMErrorCode.Parse, " ", statusCode = 404)
        val result = mapper.map(
            TurnEvent.TurnFailed(AssistantMessage(emptyList()), error),
            0L,
        )
        assertEquals("HTTP 404", (result as LlmStreamEvent.Error).message)
    }

    @Test
    fun `TurnIdleTimeout maps to Error with null message and IdleTimeout code`() {
        val result = mapper.map(
            TurnEvent.TurnIdleTimeout(AssistantMessage(emptyList())),
            0L,
        )
        val mapped = result as LlmStreamEvent.Error
        assertNull(mapped.message)
        assertEquals(LlmErrorCode.IdleTimeout, mapped.code)
    }

    @Test
    fun `TurnAborted does not produce an error event`() {
        // WHY: LlmStreamEventMapper is a stateful singleton, so TurnStarted resets state between tests.
        mapper.map(TurnEvent.TurnStarted("q"), 0L)
        assertNull(
            mapper.map(
                TurnEvent.TurnAborted(AssistantMessage(emptyList()), StopCause.UserStop),
                0L,
            )
        )
    }
}
