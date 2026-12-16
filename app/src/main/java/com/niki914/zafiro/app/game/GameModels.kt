package com.niki914.zafiro.app.game

import com.niki914.zafiro.app.ui.model.EndpointInference
import com.niki914.zafiro.repo.LlmConfigSanitizer
import com.niki914.zafiro.repo.LlmConfigsDocument
import com.niki914.zafiro.repo.SavedLlmConfig
import com.niki914.zafiro.repo.TokenCountText
import com.niki914.zafiro.settings.model.LlmProtocol
import com.niki914.zafiro.settings.model.RuntimeLlmConfig

// Only public profile metadata is held in the UI. Resolve both roles from one snapshot at Start.
internal data class GameProfile(val id: String, val name: String, val model: String) {
    val label get() = if (name.isBlank() || name == model) model else "$name · $model"
}

internal fun LlmConfigsDocument.gameProfiles(): List<GameProfile> =
    configs.filter { it.supportsImages && it.endpoint.isNotBlank() && it.model.isNotBlank() && it.id.isNotBlank() }
        .sortedByDescending { it.id == activeId }
        .map { GameProfile(it.id, it.name, it.model) }

internal fun GameProfile.distinctFrom(other: GameProfile): Boolean =
    id != other.id && !model.trim().equals(other.model.trim(), ignoreCase = true)

internal fun LlmConfigsDocument.resolveGameModel(profile: GameProfile): RuntimeLlmConfig? {
    val saved = configs.singleOrNull {
        it.id == profile.id && it.model == profile.model && it.name == profile.name &&
            it.supportsImages && it.model.isNotBlank() && it.endpoint.isNotBlank()
    } ?: return null
    return saved.toGameConfig()
}

private fun SavedLlmConfig.toGameConfig() = RuntimeLlmConfig(
    provider = provider, protocol = protocol, model = model,
    endpoint = EndpointInference.resolveRequestUrl(LlmConfigSanitizer.sanitizeEndpoint(endpoint), LlmProtocol.fromWire(protocol)),
    apiKey = LlmConfigSanitizer.sanitizeApiKey(apiKey), supportsImages = supportsImages,
    thinkingLevel = thinkingLevel, proxy = proxy, headers = headers,
    maxTokens = TokenCountText.parse(maxTokensText)?.takeIf { it > 0L }?.coerceAtMost(1500L)?.toInt() ?: 1500,
)
