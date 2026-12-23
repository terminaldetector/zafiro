package com.niki914.zafiro.chat

import com.niki914.okia.message.ContentBlock
import com.niki914.okia.message.Message
import com.niki914.okia.message.ThinkingLevel
import com.niki914.okia.protocol.ChatExchange
import com.niki914.okia.protocol.ChatRequest
import com.niki914.okia.protocol.ChatTransport
import com.niki914.okia.protocol.ProtocolCompatMapper
import com.niki914.okia.protocol.ProtocolEvent
import com.niki914.okia.protocol.openChat
import com.niki914.okia.transport.HttpEngine
import com.niki914.okia.transport.HttpRequest
import com.niki914.okia.transport.StreamResponse
import com.niki914.zafiro.settings.model.FallbackProvider
import com.niki914.zafiro.settings.model.LlmProtocol
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onCompletion

// MCP and other raw HTTP consumers use the unmodified delegate. Only chat has a fallback.
internal class ProviderKeyEngine(
    private val primary: HttpEngine,
    private val endpoint: String,
    private val firstKey: String,
    private val extra: List<String>,
    private val fallback: FallbackProvider? = null,
    private val secondary: HttpEngine? = null,
) : HttpEngine by primary, ChatTransport {
    override suspend fun openChat(request: ChatRequest): ChatExchange {
        if (request.http.url != endpoint || request.snapshot.endpoint != endpoint ||
            request.http.method != "POST" || request.snapshot.apiKey != firstKey
        ) return primary.openChat(request)
        return Pass(request).open()
    }

    private inner class Pass(private val input: ChatRequest) {
        private var route = Route(input, primary, extra)
        private var switched = false
        private var exhausted = false
        private var failure: StreamResponse.Error? = null

        private suspend fun next(): StreamResponse {
            while (true) {
                currentCoroutineContext().ensureActive()
                val request = route.next()
                if (request == null) {
                    if (switched || fallback == null || secondary == null) {
                        exhausted = true
                        return failure ?: StreamResponse.Error(429, emptyMap(), "All configured keys are cooling down")
                    }
                    switched = true
                    route = Route(input.forProvider(fallback), secondary, fallback.additionalApiKeys)
                    continue
                }
                when (val response = route.engine.stream(request)) {
                    is StreamResponse.Ok -> {
                        if (ProviderSignals.depleted(response.headers)) route.keys.pause(ProviderIssue.Limit, response.headers)
                        return response
                    }
                    is StreamResponse.Error -> {
                        val issue = ProviderSignals.http(response.statusCode, response.body) ?: return response
                        route.keys.pause(issue, response.headers)
                        failure = StreamResponse.Error(issue.status, emptyMap(), "Provider rejected request (HTTP ${issue.status})")
                    }
                }
            }
        }

        suspend fun open(): ChatExchange {
            val first = next()
            if (first is StreamResponse.Error) return ChatExchange(first, exhausted = exhausted)
            return ChatExchange(first, flow {
                var response = first as StreamResponse.Ok
                var started = false
                while (true) {
                    try {
                        val signals = StreamSignals()
                        val lines = response.lines.onEach { line ->
                            signals.line(line.data)?.let { throw Rejected(it) }
                        }.onCompletion { cause ->
                            if (cause == null) signals.finish()?.let { throw Rejected(it) }
                        }
                        route.request.mapper.parseStream(lines).collect { event ->
                            started = true
                            // The next turn can return to the original protocol. Never persist a
                            // fallback provider's private continuation or signature for that protocol.
                            if (!switched) emit(event) else when (event) {
                                is ProtocolEvent.ThinkingOpaquePayload, is ProtocolEvent.ThinkingSignature -> Unit
                                is ProtocolEvent.ToolCallReady -> emit(event.copy(signature = null))
                                else -> emit(event)
                            }
                        }
                        return@flow
                    } catch (signal: Rejected) {
                        route.keys.pause(signal.issue, response.headers)
                        failure = StreamResponse.Error(signal.issue.status, emptyMap(), "Provider rejected stream")
                        if (started) {
                            emit(streamError(signal.issue.status))
                            return@flow
                        }
                    }
                    when (val retry = next()) {
                        is StreamResponse.Ok -> response = retry
                        is StreamResponse.Error -> {
                            emit(streamError(retry.statusCode))
                            return@flow
                        }
                    }
                }
            })
        }
    }

    private class Rejected(val issue: ProviderIssue) : Exception()
    private fun streamError(code: Int) = ProtocolEvent.Error(IllegalStateException("Provider stream error ($code)"))

    private class Route(val request: ChatRequest, val engine: HttpEngine, extra: List<String>) {
        private val key = request.snapshot.apiKey
        private val header = request.http.headers.keys.singleOrNull { it.isCredential() }
        private val prefix = if (header.equals("Authorization", true)) "Bearer " else ""
        private val rotate = header != null && key.isNotBlank() && request.http.headers[header] == prefix + key &&
            request.snapshot.headers.keys.none { it.isCredential() }
        val keys = ProviderKeyAttempts(request.http.url, if (rotate) listOf(key) + extra.filter(String::isNotBlank)
            else listOf(header?.let { request.http.headers[it] }.orEmpty()))

        fun next(): HttpRequest? {
            val selected = keys.next() ?: return null
            val original = request.http
            if (!rotate || header == null) return original
            return original.copy(headers = original.headers + (header to prefix + selected))
        }
    }
}

private suspend fun ChatRequest.forProvider(profile: FallbackProvider): ChatRequest {
    val codec = ProtocolCompatMapper.from(LlmProtocol.fromWire(profile.protocol).toChatProtocol())
    val settings = snapshot.copy(
        endpoint = profile.endpoint, headers = profile.headers, apiKey = profile.apiKey, model = profile.model,
        thinkingLevel = profile.thinkingLevel.takeIf(String::isNotBlank)?.let(ThinkingLevel::fromWire),
        supportsImages = snapshot.supportsImages && profile.supportsImages,
        maxTokens = profile.maxTokens?.let { minOf(it, snapshot.maxTokens) } ?: snapshot.maxTokens,
    )
    // Signatures and opaque reasoning continuations are meaningful only to the original provider.
    val messages = history.mapNotNull { item ->
        if (item !is Message.Assistant) return@mapNotNull item
        val content = item.message.content.mapNotNull { block ->
            when (block) {
                is ContentBlock.Thinking -> null
                is ContentBlock.ToolCall -> block.copy(signature = null)
                is ContentBlock.Text -> block.copy(signature = null)
                is ContentBlock.Image -> block
            }
        }
        if (content.isEmpty()) null else Message.Assistant(item.message.copy(content = content, reasoningSignature = null))
    }
    return ChatRequest(codec.buildRequest(settings, messages), codec, settings, messages)
}
