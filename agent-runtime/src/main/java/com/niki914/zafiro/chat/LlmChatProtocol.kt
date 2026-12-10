package com.niki914.zafiro.chat

import com.niki914.okia.protocol.AnthropicMessagesProtocol
import com.niki914.okia.protocol.ChatProtocol
import com.niki914.okia.protocol.GoogleOpenAiCompat
import com.niki914.okia.protocol.OpenAIChatCompletionCompat
import com.niki914.okia.protocol.OpenAIChatCompletionProtocol
import com.niki914.okia.protocol.OpenAIResponsesProtocol
import com.niki914.zafiro.settings.model.LlmProtocol
import kotlinx.serialization.json.Json

internal fun LlmProtocol.toChatProtocol(): ChatProtocol = when (this) {
    LlmProtocol.DeepSeek -> OpenAIChatCompletionProtocol()
    LlmProtocol.OpenAiChatCompletions ->
        OpenAIChatCompletionProtocol(Json, OpenAIChatCompletionCompat())

    LlmProtocol.GoogleOpenAi ->
        OpenAIChatCompletionProtocol(Json, GoogleOpenAiCompat())

    LlmProtocol.OpenAiResponses -> OpenAIResponsesProtocol()
    LlmProtocol.AnthropicMessages -> AnthropicMessagesProtocol()
}

