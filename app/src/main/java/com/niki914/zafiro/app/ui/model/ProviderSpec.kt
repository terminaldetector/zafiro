package com.niki914.zafiro.app.ui.model

import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.niki914.zafiro.app.R

enum class ProviderPool(val titleRes: Int) {
    ModelProviders(R.string.zephyr_pool_providers),
    Gateways(R.string.zephyr_pool_gateways),
    Local(R.string.zephyr_pool_local),
    Other(R.string.zephyr_pool_other),
}

sealed interface ProviderSpec {
    val id: String
    val pool: ProviderPool get() = ProviderPool.ModelProviders
    val brandName: String
    val officialEndpoint: String
    val exampleModelId: String
    val initialModelId: String? get() = null
    val initialSupportsImages: Boolean get() = true
    val allowsCustomEndpointInNewConfig: Boolean
    val defaultProtocol: String
    val needsCustomEndpoint: Boolean get() = false
    val requiresApiKey: Boolean get() = true

    @get:StringRes
    val brandNameRes: Int? get() = null

    @get:StringRes
    val summaryRes: Int? get() = null

    @get:DrawableRes
    val iconRes: Int
    val tintIcon: Boolean
    val visualTokens: ProviderVisualTokens
}

data class ProviderVisualTokens(
    val button: ProviderButtonTokens,
)

data class ProviderButtonTokens(
    @ColorRes val darkContainerColorRes: Int? = null,
    @ColorRes val lightContainerColorRes: Int? = null,
    @ColorRes val darkContentColorRes: Int? = null,
    @ColorRes val lightContentColorRes: Int? = null,
    @ColorRes val darkIconColorRes: Int? = null,
    @ColorRes val lightIconColorRes: Int? = null,
)

object ProviderSpecs {
    val default: ProviderSpec = DeepSeekSpec

    val all: List<ProviderSpec> = listOf(
        AnthropicSpec,
        OpenAiSpec,
        OpenRouterSpec,
        DeepSeekSpec,
        GoogleSpec,
        KimiSpec,
        BailianSpec,
        SiliconFlowSpec,
        VolcengineCodingPlanSpec,
        OpenCodeSpec,
        CommandCodeSpec,
        ChatProvider("xai", "xAI", "https://api.x.ai/v1", "grok-4.5"),
        ChatProvider("mistral", "Mistral", "https://api.mistral.ai/v1", "mistral-large-latest"),
        ChatProvider("groq", "Groq", "https://api.groq.com/openai/v1", "llama-3.3-70b-versatile"),
        ChatProvider("cerebras", "Cerebras", "https://api.cerebras.ai/v1", "gpt-oss-120b"),
        ChatProvider("togetherai", "Together AI", "https://api.together.xyz/v1", "zai-org/GLM-5.2"),
        ChatProvider("fireworks-ai", "Fireworks AI", "https://api.fireworks.ai/inference/v1", "accounts/fireworks/models/deepseek-v4p1-flash"),
        ChatProvider("perplexity", "Perplexity", "https://api.perplexity.ai", "sonar"),
        ChatProvider("huggingface", "Hugging Face", "https://router.huggingface.co/v1", "openai/gpt-oss-120b", ProviderPool.Gateways),
        ChatProvider("nvidia", "NVIDIA NIM", "https://integrate.api.nvidia.com/v1", "z-ai/glm-5.3-flash"),
        ChatProvider("opencode-zen", "OpenCode Zen", "https://opencode.ai/zen/v1", "big-pickle", ProviderPool.Gateways),
        ChatProvider("tokenharbor", "Token Harbor", "https://tokenharbor.ai/v1", "gpt-5.6-terra-fast", ProviderPool.Gateways),
        ChatProvider("requesty", "Requesty", "https://router.requesty.ai/v1", "glm-5.4", ProviderPool.Gateways),
        ChatProvider("302ai", "302.AI", "https://api.302.ai/v1", "gpt-4.1-mini", ProviderPool.Gateways),
        ChatProvider("chutes", "Chutes", "https://llm.chutes.ai/v1", "google/gemma-4-31B-turbo-TEE", ProviderPool.Gateways),
        ChatProvider("helicone", "Helicone", "https://ai-gateway.helicone.ai/v1", "gpt-4.1-mini", ProviderPool.Gateways),
        ChatProvider("llmgateway", "DevPass (LLM Gateway)", "https://api.llmgateway.io/v1", "glm-5.4", ProviderPool.Gateways),
        ChatProvider("zenmux", "ZenMux", "https://zenmux.ai/api/v1", "openai/gpt-5", ProviderPool.Gateways),
        ChatProvider("synthetic", "Synthetic", "https://api.synthetic.new/openai/v1", "hf:openai/gpt-oss-120b", ProviderPool.Gateways),
        ChatProvider("ollama", "Ollama", "http://127.0.0.1:11434/v1", "llama3.2", ProviderPool.Local),
        ChatProvider("lmstudio", "LM Studio", "http://127.0.0.1:1234/v1", "local-model", ProviderPool.Local),
        ChatProvider("llamacpp", "llama.cpp", "http://127.0.0.1:8080/v1", "local-model", ProviderPool.Local),
        CustomProviderSpec,
    )

    fun find(providerId: String?): ProviderSpec {
        return all.firstOrNull { it.id == providerId } ?: default
    }
}

private data object VolcengineCodingPlanSpec : ProviderSpec {
    override val id: String = "volcengine"
    override val brandName: String = "火山引擎"
    override val officialEndpoint: String =
        "https://ark.cn-beijing.volces.com/api/coding/v3/responses"
    override val exampleModelId: String = "ark-code-latest"
    override val initialModelId: String = "ark-code-latest"
    override val allowsCustomEndpointInNewConfig: Boolean = false
    override val defaultProtocol: String = "openai-responses"
    override val iconRes: Int = R.drawable.volcengine
    override val tintIcon: Boolean = false
    override val visualTokens: ProviderVisualTokens = ProviderVisualTokens(
        button = ProviderButtonTokens(
            darkContainerColorRes = R.color.provider_volcengine_button_dark_container,
            lightContainerColorRes = R.color.provider_volcengine_button_light_container,
            darkContentColorRes = R.color.provider_volcengine_button_dark_content,
            lightContentColorRes = R.color.provider_volcengine_button_light_content,
        ),
    )
}

private data object DeepSeekSpec : ProviderSpec {
    override val id: String = "deepseek"
    override val brandName: String = "DeepSeek"
    override val officialEndpoint: String = "https://api.deepseek.com/responses"
    override val exampleModelId: String = "deepseek-v4-pro"
    override val allowsCustomEndpointInNewConfig: Boolean = false

    // WHY: DeepSeek's /responses gateway implements the OpenAI Responses wire protocol.
    override val defaultProtocol: String = "openai-responses"
    override val iconRes: Int = R.drawable.deepseek
    override val tintIcon: Boolean = true
    override val visualTokens: ProviderVisualTokens = ProviderVisualTokens(
        button = ProviderButtonTokens(
            darkContainerColorRes = R.color.provider_deepseek_button_dark_container,
            lightContainerColorRes = R.color.provider_deepseek_button_light_container,
            darkContentColorRes = R.color.provider_deepseek_button_dark_content,
            lightContentColorRes = R.color.provider_deepseek_button_light_content,
        ),
    )
}

private data object OpenAiSpec : ProviderSpec {
    override val id: String = "openai"
    override val brandName: String = "OpenAI"
    override val officialEndpoint: String = "https://api.openai.com/v1/responses"
    override val exampleModelId: String = "gpt-5.4"
    override val allowsCustomEndpointInNewConfig: Boolean = true
    override val defaultProtocol: String = "openai-responses"
    override val summaryRes: Int = R.string.ui_provider_official_and_relay_summary
    override val iconRes: Int = R.drawable.openai
    override val tintIcon: Boolean = true
    override val visualTokens: ProviderVisualTokens = ProviderVisualTokens(
        button = ProviderButtonTokens(
            darkContainerColorRes = R.color.provider_openai_button_dark_container,
            lightContainerColorRes = R.color.provider_openai_button_light_container,
            darkContentColorRes = R.color.provider_openai_button_dark_content,
            lightContentColorRes = R.color.provider_openai_button_light_content,
        ),
    )
}

private data object AnthropicSpec : ProviderSpec {
    override val id: String = "anthropic"
    override val brandName: String = "Anthropic"
    override val officialEndpoint: String = "https://api.anthropic.com/v1/messages"
    override val exampleModelId: String = "claude-sonnet-4-6"
    override val allowsCustomEndpointInNewConfig: Boolean = true
    override val defaultProtocol: String = "anthropic-messages"
    override val summaryRes: Int = R.string.ui_provider_official_and_relay_summary
    override val iconRes: Int = R.drawable.anthropic
    override val tintIcon: Boolean = true
    override val visualTokens: ProviderVisualTokens = ProviderVisualTokens(
        button = ProviderButtonTokens(
            darkContainerColorRes = R.color.provider_anthropic_button_dark_container,
            lightContainerColorRes = R.color.provider_anthropic_button_light_container,
            darkContentColorRes = R.color.provider_anthropic_button_dark_content,
            lightContentColorRes = R.color.provider_anthropic_button_light_content,
        ),
    )
}

private data object GoogleSpec : ProviderSpec {
    override val id: String = "google"
    override val brandName: String = "Google"
    override val officialEndpoint: String =
        "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions"
    override val exampleModelId: String = "gemini-3.5-flash"
    override val allowsCustomEndpointInNewConfig: Boolean = true

    // WHY: Google's OpenAI-compatible endpoint requires google-openai (not openai-chat-completions) to round-trip tool-call signatures.
    override val defaultProtocol: String = "google-openai"
    override val iconRes: Int = R.drawable.gemini
    override val tintIcon: Boolean = false
    override val visualTokens: ProviderVisualTokens = ProviderVisualTokens(
        button = ProviderButtonTokens(),
    )
}

private data object BailianSpec : ProviderSpec {
    override val id: String = "bailian"
    override val brandName: String = "阿里百炼"
    override val officialEndpoint: String =
        "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions"
    override val exampleModelId: String = "qwen-max"
    override val allowsCustomEndpointInNewConfig: Boolean = false
    override val defaultProtocol: String = "openai-chat-completions"
    override val iconRes: Int = R.drawable.bailian
    override val tintIcon: Boolean = false
    override val visualTokens: ProviderVisualTokens = ProviderVisualTokens(
        button = ProviderButtonTokens(),
    )
}

private data object KimiSpec : ProviderSpec {
    override val id: String = "kimi"
    override val brandName: String = "Kimi"
    override val officialEndpoint: String = "https://api.moonshot.cn/v1/chat/completions"
    override val exampleModelId: String = "kimi-latest"
    override val allowsCustomEndpointInNewConfig: Boolean = false
    override val defaultProtocol: String = "openai-chat-completions"
    override val iconRes: Int = R.drawable.kimi
    override val tintIcon: Boolean = false
    override val visualTokens: ProviderVisualTokens = ProviderVisualTokens(
        button = ProviderButtonTokens(),
    )
}

private data object SiliconFlowSpec : ProviderSpec {
    override val pool = ProviderPool.Gateways
    override val id: String = "siliconflow"
    override val brandName: String = "硅基流动"
    override val officialEndpoint: String = "https://api.siliconflow.cn/v1/chat/completions"
    override val exampleModelId: String = "Qwen3-72B"
    override val allowsCustomEndpointInNewConfig: Boolean = false
    override val defaultProtocol: String = "openai-chat-completions"
    override val iconRes: Int = R.drawable.siliconflow
    override val tintIcon: Boolean = true
    override val visualTokens: ProviderVisualTokens = ProviderVisualTokens(
        button = ProviderButtonTokens(
            darkContainerColorRes = R.color.provider_siliconflow_button_dark_container,
            lightContainerColorRes = R.color.provider_siliconflow_button_light_container,
            darkContentColorRes = R.color.provider_siliconflow_button_dark_content,
            lightContentColorRes = R.color.provider_siliconflow_button_light_content,
        ),
    )
}

private data object OpenRouterSpec : ProviderSpec {
    override val pool = ProviderPool.Gateways
    override val id: String = "openrouter"
    override val brandName: String = "OpenRouter"
    override val officialEndpoint: String = "https://openrouter.ai/api/v1/chat/completions"
    override val exampleModelId: String = "auto"
    override val allowsCustomEndpointInNewConfig: Boolean = false
    override val defaultProtocol: String = "openai-chat-completions"
    override val iconRes: Int = R.drawable.openrouter
    override val tintIcon: Boolean = true
    override val visualTokens: ProviderVisualTokens = ProviderVisualTokens(
        button = ProviderButtonTokens(
            darkContainerColorRes = R.color.provider_openrouter_button_dark_container,
            lightContainerColorRes = R.color.provider_openrouter_button_light_container,
            darkContentColorRes = R.color.provider_openrouter_button_dark_content,
            lightContentColorRes = R.color.provider_openrouter_button_light_content,
            darkIconColorRes = R.color.provider_openrouter_icon_dark,
            lightIconColorRes = R.color.provider_openrouter_icon_light,
        ),
    )
}

private data object CommandCodeSpec : ProviderSpec {
    override val pool = ProviderPool.Gateways
    override val id: String = "command-code"
    override val brandName: String = "Command Code"
    override val officialEndpoint: String =
        "https://api.commandcode.ai/provider/v1/chat/completions"
    override val exampleModelId: String = "z-ai/glm-5.3-flash"
    override val allowsCustomEndpointInNewConfig: Boolean = false
    override val defaultProtocol: String = "openai-chat-completions"
    override val iconRes: Int = R.drawable.command_code
    override val tintIcon: Boolean = true
    override val visualTokens: ProviderVisualTokens = ProviderVisualTokens(
        button = ProviderButtonTokens(
            darkContainerColorRes = R.color.provider_command_code_button_dark_container,
            lightContainerColorRes = R.color.provider_command_code_button_light_container,
            darkContentColorRes = R.color.provider_command_code_button_dark_content,
            lightContentColorRes = R.color.provider_command_code_button_light_content,
        ),
    )
}

private data object OpenCodeSpec : ProviderSpec {
    override val pool = ProviderPool.Gateways
    override val id: String = "opencode"
    override val brandName: String = "OpenCode Zen Go"
    override val officialEndpoint: String = "https://opencode.ai/zen/go/v1/chat/completions"
    override val exampleModelId: String = "deepseek-v4-flash"
    override val allowsCustomEndpointInNewConfig: Boolean = false
    override val defaultProtocol: String = "openai-chat-completions"
    override val iconRes: Int = R.drawable.opencode
    override val tintIcon: Boolean = true
    override val visualTokens: ProviderVisualTokens = ProviderVisualTokens(
        button = ProviderButtonTokens(
            darkContainerColorRes = R.color.provider_opencode_button_dark_container,
            lightContainerColorRes = R.color.provider_opencode_button_light_container,
            darkContentColorRes = R.color.provider_opencode_button_dark_content,
            lightContentColorRes = R.color.provider_opencode_button_light_content,
        ),
    )
}

private data object CustomProviderSpec : ProviderSpec {
    override val pool = ProviderPool.Other
    override val id: String = "custom"
    override val brandName: String = "Custom"
    override val brandNameRes: Int = R.string.ui_provider_custom
    override val officialEndpoint: String = ""
    override val exampleModelId: String = "llama3.2"
    override val allowsCustomEndpointInNewConfig: Boolean = true
    override val needsCustomEndpoint: Boolean = true
    override val requiresApiKey: Boolean = false
    override val defaultProtocol: String = "openai-chat-completions"
    override val iconRes: Int = android.R.drawable.ic_menu_preferences
    override val tintIcon: Boolean = true
    override val visualTokens: ProviderVisualTokens = ProviderVisualTokens(
        button = ProviderButtonTokens(),
    )
}


private data class ChatProvider(
    override val id: String,
    override val brandName: String,
    val apiBase: String,
    override val exampleModelId: String,
    override val pool: ProviderPool = ProviderPool.ModelProviders,
) : ProviderSpec {
    override val officialEndpoint: String = "$apiBase/chat/completions"
    override val needsCustomEndpoint: Boolean = pool == ProviderPool.Local
    override val allowsCustomEndpointInNewConfig: Boolean = needsCustomEndpoint
    override val requiresApiKey: Boolean = !needsCustomEndpoint
    override val initialSupportsImages: Boolean = false
    override val defaultProtocol: String = "openai-chat-completions"
    override val iconRes: Int = android.R.drawable.ic_menu_manage
    override val tintIcon: Boolean = true
    override val visualTokens = ProviderVisualTokens(button = ProviderButtonTokens())
}
