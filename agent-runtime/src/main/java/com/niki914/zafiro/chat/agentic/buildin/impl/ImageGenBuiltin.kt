package com.niki914.zafiro.chat.agentic.buildin.impl

import com.niki914.zafiro.api.Agent
import com.niki914.zafiro.api.model.ApprovalDecision
import com.niki914.zafiro.api.model.ApprovalRequest
import com.niki914.zafiro.chat.agentic.SharedImageCodec
import com.niki914.zafiro.chat.agentic.ToolExecutionPreflight
import com.niki914.zafiro.chat.agentic.buildin.BuiltinTool
import com.niki914.zafiro.chat.agentic.buildin.BuiltinToolRequest
import com.niki914.zafiro.chat.agentic.buildin.BuiltinToolResult
import com.niki914.zafiro.chat.agentic.currentAgentControl
import com.niki914.zafiro.chat.agentic.image.ImageFormat
import com.niki914.zafiro.chat.agentic.image.IngestResult
import com.niki914.zafiro.chat.agentic.toImageToolResult
import com.niki914.zafiro.settings.RuntimeEnvironment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.util.UUID

class ImageGenBuiltin : BuiltinTool() {
    override val name = "image_gen"
    override val defaultEnabled = true
    override val description = "Generate one image from a user-requested text prompt with the active HTTPS " +
        "provider's OpenAI-compatible Images API or OpenRouter multimodal chat. Requires approval and may incur charges. Returns the original " +
        "file and an inline preview. Do not retry automatically. Never pass credentials or provider URLs."
    override val inputSchemaJson = """
        {
          "type":"object",
          "properties":{
            "prompt":{"type":"string","minLength":1,"maxLength":16000},
            "model":{"type":"string","description":"Image model ID on this provider, default gpt-image-1 or google/gemini-2.5-flash-image on OpenRouter."},
            "size":{"type":"string","enum":["auto","1024x1024","1536x1024","1024x1536","1792x1024","1024x1792"]},
            "ui_intent":{"type":"string"}
          },
          "additionalProperties":false,
          "required":["prompt"]
        }
    """.trimIndent()

    override suspend fun invoke(request: BuiltinToolRequest): BuiltinToolResult {
        val args = ImageGenArgs.parse(request.argumentsJson)
            ?: return BuiltinToolResult.failure("INVALID_ARGUMENTS", "Provide a prompt, optional model and supported size.")
        val agent = currentAgentControl() as? Agent
            ?: return BuiltinToolResult.failure("CHAT_REQUIRED", "Start image generation in a chat.")
        return try {
            val config = RuntimeEnvironment.requireSettingsGateway().readLlmConfig(
                configId = agent.boundConfigId.takeIf { it.isNotBlank() },
            )
            val endpoint = imageGenEndpoint(config.endpoint)
            if (endpoint == null || config.apiKey.isBlank()) {
                return BuiltinToolResult.failure("CONFIG_REQUIRED", "Choose an HTTPS Images API provider with an API key.")
            }
            val codec = SharedImageCodec.get()
                ?: return BuiltinToolResult.failure("CODEC_UNAVAILABLE", "Image storage is not ready.")
            val root = FileOperationSupport.defaultAnchorDir()
                ?: return BuiltinToolResult.failure("NO_STORAGE", "Image storage unavailable.")
            val directory = withContext(Dispatchers.IO) { imageGenDirectory(root) }
            val policy = ToolExecutionPreflight().evaluate(directory.absolutePath, name)
            if (!policy.allowed) return BuiltinToolResult.failure(policy.code, policy.reason)
            val modelId = args.model(endpoint.host == "openrouter.ai")
            val approval = agent.decideApproval(ApprovalRequest.ToolExecution(
                toolName = name,
                command = "POST ${endpoint.host} · $modelId · ${args.size} · 1\n${args.prompt}",
                ruleName = "Image generation · possible API charge",
                matchedPattern = modelId,
            ))
            if (approval != ApprovalDecision.Allow) {
                return BuiltinToolResult.failure("CONFIRM_DENIED", "No image request sent.")
            }
            withContext(Dispatchers.IO) {
                val bytes = ImageGenApi.generate(endpoint, config.apiKey, config.proxy, args)
                val extension = imageGenExtension(bytes)
                val preview = codec.ingestBytes(bytes, "image/$extension") as? IngestResult.Ok
                    ?: return@withContext BuiltinToolResult.failure("INVALID_IMAGE", "Provider returned an unreadable image.")
                // Keep original resolution and alpha separately from the chat's size-limited JPEG preview.
                val original = File(imageGenDirectory(root), "image-${UUID.randomUUID()}.$extension")
                val check = ToolExecutionPreflight().evaluate(original.absolutePath, name)
                if (!check.allowed) return@withContext BuiltinToolResult.failure(check.code, check.reason)
                Files.write(original.toPath(), bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
                val result = preview.toImageToolResult("Generated one image. Original: ${original.absolutePath}")
                result.copy(data = JsonObject(result.data + ("original_path" to JsonPrimitive(original.absolutePath))))
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            // Provider payloads and exceptions can contain private prompts or signed URLs.
            BuiltinToolResult.failure(
                (error as? ImageGenError)?.code ?: "IMAGE_GENERATION_FAILED",
                "Could not return the image. Check the provider and billing status before retrying.",
            )
        }
    }
}

internal fun imageGenExtension(bytes: ByteArray): String {
    if (bytes.size > ImageFormat.MAX_IMAGE_BYTES || !ImageFormat.hasImageMagic(bytes)) {
        throw ImageGenError("INVALID_IMAGE")
    }
    return when (bytes[0].toInt() and 255) {
        0x89 -> "png"
        0xff -> "jpeg"
        0x52 -> "webp"
        else -> throw ImageGenError("INVALID_IMAGE")
    }
}

internal fun imageGenDirectory(root: File): File {
    val directory = File(root.canonicalFile, "generated_images")
    if (directory.canonicalFile != directory || (!directory.isDirectory && !directory.mkdirs())) {
        throw ImageGenError("IMAGE_SAVE_FAILED")
    }
    return directory
}
