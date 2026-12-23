package com.niki914.okia.protocol

import com.niki914.okia.message.Message
import com.niki914.okia.transport.HttpEngine
import com.niki914.okia.transport.HttpRequest
import com.niki914.okia.transport.StreamResponse
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

// Keep the already serialized request for the primary endpoint. A different protocol needs
// the post-hook messages and tool snapshot, never the first provider's serialized body.
class ChatRequest(
    val http: HttpRequest,
    val mapper: ProtocolCompatMapper,
    val snapshot: RequestSnapshot,
    val history: List<Message>,
)

class ChatExchange(
    val response: StreamResponse,
    val events: Flow<ProtocolEvent> = emptyFlow(),
    val exhausted: Boolean = false,
)

interface ChatTransport : HttpEngine {
    suspend fun openChat(request: ChatRequest): ChatExchange
}

suspend fun HttpEngine.openChat(request: ChatRequest): ChatExchange {
    if (this is ChatTransport) return openChat(request)
    val response = stream(request.http)
    if (response !is StreamResponse.Ok) return ChatExchange(response)
    // Let the loop reject unsupported content types before invoking the parser.
    return ChatExchange(response, flow { emitAll(request.mapper.parseStream(response.lines)) })
}
