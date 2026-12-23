package com.niki914.zafiro.chat

import com.niki914.okia.message.ContentBlock
import com.niki914.okia.message.Message
import com.niki914.okia.message.ThinkingLevel
import com.niki914.okia.protocol.ProtocolEvent
import com.niki914.okia.protocol.ChatRequest
import com.niki914.okia.protocol.ProtocolCompatMapper
import com.niki914.okia.protocol.openChat
import com.niki914.okia.protocol.RequestSnapshot
import com.niki914.okia.tooling.ToolDescriptor
import com.niki914.okia.tooling.ToolKind
import com.niki914.okia.transport.HttpTimeouts
import com.niki914.okia.transport.OkHttpEngine
import com.niki914.okia.transport.StreamResponse
import com.niki914.zafiro.api.util.runCatchingCancellable
import com.niki914.zafiro.settings.model.LlmProtocol
import com.niki914.zafiro.settings.model.RuntimeLlmConfig
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

sealed interface ModelProbeResult {
    data object Failed : ModelProbeResult
    data class HttpFailure(val statusCode: Int) : ModelProbeResult
    data object Responded : ModelProbeResult
    data object ToolCallingVerified : ModelProbeResult
}

object ModelConnectionProbe {
    suspend fun check(config: RuntimeLlmConfig): ModelProbeResult {
        val protocol = LlmProtocol.fromWire(config.protocol).toChatProtocol()
        val engine = config.pooledEngine() ?: OkHttpEngine(proxyUrl = config.proxy)
        val snapshot = RequestSnapshot(
            endpoint = config.endpoint,
            apiKey = config.apiKey,
            model = config.model,
            systemPrompt = null,
            temperature = 1.0f,
            maxTokens = config.maxTokens.coerceIn(1, 512),
            headers = config.headers,
            timeouts = HttpTimeouts(8_000, 15_000, 8_000),
            tools = emptyList(),
            thinkingLevel = config.thinkingLevel.takeIf(String::isNotBlank)?.let(ThinkingLevel::fromWire),
        )

        suspend fun request(prompt: String, tools: List<ToolDescriptor>): ModelProbeResult =
            withTimeoutOrNull(18_000) {
                runCatchingCancellable {
                    val message = Message.User(listOf(ContentBlock.Text(prompt)))
                    val settings = snapshot.copy(tools = tools)
                    val history = listOf(message)
                    val request = ChatRequest(protocol.buildRequest(settings, history),
                        ProtocolCompatMapper.from(protocol), settings, history)
                    val exchange = engine.openChat(request)
                    val failed = exchange.response as? StreamResponse.Error
                    if (failed != null) return@runCatchingCancellable ModelProbeResult.HttpFailure(failed.statusCode)
                    val result = exchange.events.firstOrNull { event ->
                        when (event) {
                            is ProtocolEvent.TextDelta -> tools.isEmpty() && event.text.isNotBlank()
                            is ProtocolEvent.ToolCallReady -> {
                                val arguments = runCatching { Json.parseToJsonElement(event.argumentsJson) }.getOrNull()
                                tools.isNotEmpty() && event.toolName == PROBE_TOOL.wireName && arguments is JsonObject
                            }
                            is ProtocolEvent.Error -> true
                            else -> false
                        }
                    }
                    when (result) {
                        is ProtocolEvent.ToolCallReady -> ModelProbeResult.ToolCallingVerified
                        is ProtocolEvent.TextDelta -> ModelProbeResult.Responded
                        else -> ModelProbeResult.Failed
                    }
                }.getOrDefault(ModelProbeResult.Failed)
            } ?: ModelProbeResult.Failed

        try {
            val toolResult = request(
                "Call the ${PROBE_TOOL.wireName} tool once with an empty JSON object.",
                listOf(PROBE_TOOL),
            )
            if (toolResult == ModelProbeResult.ToolCallingVerified ||
                toolResult is ModelProbeResult.HttpFailure && toolResult.statusCode in setOf(401, 402, 403, 429, 503)
            ) return toolResult
            return request("Reply with the single word OK.", emptyList())
        } finally {
            engine.close()
        }
    }

    private val PROBE_TOOL = ToolDescriptor(
        name = "zephyr_connection_probe",
        description = "A connection test function with no arguments.",
        inputSchemaJson = """{"type":"object","properties":{},"additionalProperties":false}""",
        kind = ToolKind.Local,
    )
}
