// 保护：跨协议切换不能泄露原服务的凭证或重放已开始的回答；耗尽密钥必须停止。
package com.niki914.zafiro.chat

import com.niki914.okia.message.ContentBlock
import com.niki914.okia.message.Message
import com.niki914.okia.protocol.ChatRequest
import com.niki914.okia.protocol.ProtocolCompatMapper
import com.niki914.okia.protocol.ProtocolEvent
import com.niki914.okia.protocol.RequestSnapshot
import com.niki914.okia.transport.HttpEngine
import com.niki914.okia.transport.HttpRequest
import com.niki914.okia.transport.HttpTimeouts
import com.niki914.okia.transport.SseLine
import com.niki914.okia.transport.StreamResponse
import com.niki914.zafiro.settings.model.FallbackProvider
import com.niki914.zafiro.settings.model.LlmProtocol
import java.util.UUID
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ProviderKeyEngineTest {
    private val endpoint = "https://primary.test/${UUID.randomUUID()}/chat/completions"
    private val fallback = FallbackProvider("https://backup.test/${UUID.randomUUID()}/messages",
        "alternate", "anthropic-messages", "alt", listOf("alt2"), headers = mapOf("Tenant" to "second"))
    private val rejection = """{"error":{"code":"insufficient_quota"}}"""
    private val delta = """{"choices":[{"index":0,"delta":{"content":"hi"},"finish_reason":null}]}"""
    private val done = """{"choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}"""

    private fun sse(vararg packets: String, headers: Map<String, String> = emptyMap()) =
        StreamResponse.Ok(200, headers, packets.flatMap { listOf(SseLine("data: $it"), SseLine("")) }.asFlow())

    private inner class Server : HttpEngine {
        val calls = mutableListOf<HttpRequest>()
        val replies = ArrayDeque<StreamResponse>()
        override suspend fun stream(request: HttpRequest): StreamResponse {
            calls.add(request)
            return replies.removeFirstOrNull() ?: sse(delta, done)
        }
        override suspend fun unary(request: HttpRequest) = error("Unexpected unary")
        override fun close() = Unit
    }

    private val primary = Server()
    private val backup = Server()

    private suspend fun send(backupEnabled: Boolean = true, custom: Map<String,String> = emptyMap(),
                             protocol: LlmProtocol = LlmProtocol.OpenAiChatCompletions) =
        ProviderKeyEngine(primary, endpoint, "one", listOf("two"),
            fallback.takeIf { backupEnabled }, backup).let { engine ->
            val snapshot = RequestSnapshot(endpoint, "one", "main", "instructions", 1f, 64,
                mapOf("Private" to "first") + custom, HttpTimeouts(100, 100, 100), emptyList())
            val messages = listOf(Message.User(listOf(ContentBlock.Text("question"))))
            val mapper = ProtocolCompatMapper.from(protocol.toChatProtocol())
            engine.openChat(ChatRequest(mapper.buildRequest(snapshot, messages), mapper, snapshot, messages))
        }

    @Test fun allPrimaryCredentialsThenRebuildForAnotherProtocolWithoutPrimaryHeaders() = runTest {
        primary.replies.add(StreamResponse.Error(401, emptyMap(), ""))
        primary.replies.add(StreamResponse.Error(402, emptyMap(), ""))
        backup.replies.add(StreamResponse.Error(429, emptyMap(), ""))
        backup.replies.add(StreamResponse.Ok(200, emptyMap(), listOf(
            SseLine("event: content_block_delta"),
            SseLine("""data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"ok"}}"""),
            SseLine(""), SseLine("event: message_stop"), SseLine("""data: {"type":"message_stop"}"""), SseLine("")
        ).asFlow()))
        val events = send().events.toList()
        assertEquals(listOf("Bearer one", "Bearer two"), primary.calls.map { it.headers["Authorization"] })
        assertEquals(listOf("alt", "alt2"), backup.calls.map { it.headers["x-api-key"] })
        assertTrue(events.contains(ProtocolEvent.TextDelta("ok")) && backup.calls.all {
            it.url == fallback.endpoint && "Private" !in it.headers && "Authorization" !in it.headers &&
                it.headers["Tenant"] == "second" && "alternate" in it.body.orEmpty() && "question" in it.body.orEmpty()
        })
    }

    @Test fun quotaEventBeforeContentAndStructured403SwitchWithoutConsumingText() = runTest {
        primary.replies.add(sse(rejection))
        primary.replies.add(StreamResponse.Error(403, emptyMap(), """{"error":{"type":"invalid_api_key"}}"""))
        send().events.toList()
        assertEquals(2, primary.calls.size)
        assertEquals(1, backup.calls.size)
    }

    @Test fun partialResponseCannotTriggerReplayEvenIfNextLineReportsQuota() = runTest {
        primary.replies.add(sse(delta, rejection))
        val events = send().events.toList()
        assertEquals(ProtocolEvent.TextDelta("hi"), events.first())
        assertTrue(events.last() is ProtocolEvent.Error)
        assertEquals(1, primary.calls.size + backup.calls.size)
    }

    @Test fun providerOutageSkipsOtherKeysAndRemembersCooldownAcrossTurns() = runTest {
        primary.replies.add(StreamResponse.Error(503, emptyMap(), ""))
        repeat(2) { send() }
        assertEquals(1, primary.calls.size)
        assertEquals(listOf("alt", "alt2"), backup.calls.map { it.headers["x-api-key"] })
    }

    @Test fun noBackupMeansOnePassEvenWithBothKeysRejected() = runTest {
        repeat(2) { primary.replies.add(StreamResponse.Error(401, emptyMap(), "")) }
        repeat(2) { assertTrue(send(false, protocol = LlmProtocol.AnthropicMessages).exhausted) }
        assertEquals(listOf("one", "two"), primary.calls.map { it.headers["x-api-key"] })
        assertTrue(backup.calls.isEmpty())
    }

    @Test fun zeroRemainingHeaderOnlyAffectsLaterRequests() = runTest {
        primary.replies.add(sse(delta, done, headers = mapOf("X-RateLimit-Remaining-Tokens" to "0")))
        repeat(3) { send().events.toList() }
        assertEquals(listOf("Bearer one", "Bearer two", "Bearer two"), primary.calls.map { it.headers["Authorization"] })
    }

    @Test fun genericDenialServerFailureAndAssistantTextDoNotSwitchProviders() = runTest {
        primary.replies.add(StreamResponse.Error(403, emptyMap(), """{"error":{"code":"content_filter"}}"""))
        primary.replies.add(StreamResponse.Error(500, emptyMap(), ""))
        primary.replies.add(sse(delta.replace("hi", "insufficient_quota"), done))
        repeat(3) { send().events.toList() }
        assertEquals(3, primary.calls.size)
        assertTrue(backup.calls.isEmpty())
    }

    @Test fun overrideHeaderIsNotReplacedByRotatingProfileKeys() = runTest {
        primary.replies.add(StreamResponse.Error(401, emptyMap(), ""))
        send(false, mapOf("Authorization" to "Basic own"))
        assertEquals("Basic own", primary.calls.single().headers["Authorization"])
    }

    @Test fun retryAfterRestoresAKeyOnlyWhenThePauseExpires() {
        var time = 0L
        val cursor = KeyCursor(2) { time }
        fun pass() = ProviderKeyAttempts(listOf("a", "b"), cursor)
        val start = pass()
        start.next()
        start.pause(ProviderIssue.Limit, mapOf("Retry-After" to "10"))
        time = 9999
        assertEquals(listOf("b", "b"), listOf(pass().next(), pass().next()))
        time++
        assertEquals("a", pass().next())
    }

    @Test fun multilineErrorWithoutTrailingSeparatorSwitchesOnTheCompleteEvent() = runTest {
        primary.replies.add(StreamResponse.Ok(200, emptyMap(), listOf(
            SseLine("event: error"), SseLine("data: {"), SseLine("data: \"code\":\"rate_limit_exceeded\"}")
        ).asFlow()))
        val events = send().events.toList()
        assertTrue(events.contains(ProtocolEvent.TextDelta("hi")))
        assertEquals(listOf("Bearer one", "Bearer two"), primary.calls.map { it.headers["Authorization"] })
    }

    @Test fun resetUsesOnlyTheDepletedBudgetAndHonorsExplicitServerDelay() {
        val headers = mapOf("X-RateLimit-Remaining-Tokens" to "0", "X-RateLimit-Reset-Tokens" to "1m30s",
            "X-RateLimit-Remaining-Requests" to "2", "X-RateLimit-Reset-Requests" to "1h")
        assertEquals(90000L, ProviderSignals.delayMs(ProviderIssue.Limit, headers))
        assertEquals(1500L, ProviderSignals.delayMs(ProviderIssue.Limit, headers + ("Retry-After" to "1.5")))
    }
}
