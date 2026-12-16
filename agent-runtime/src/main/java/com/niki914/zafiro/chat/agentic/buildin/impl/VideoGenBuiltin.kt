package com.niki914.zafiro.chat.agentic.buildin.impl

import com.niki914.zafiro.api.Agent
import com.niki914.zafiro.api.model.ApprovalDecision
import com.niki914.zafiro.api.model.ApprovalRequest
import com.niki914.zafiro.chat.agentic.ToolExecutionPreflight
import com.niki914.zafiro.chat.agentic.buildin.BuiltinToolRequest
import com.niki914.zafiro.chat.agentic.buildin.TextResultBuiltinTool
import com.niki914.zafiro.chat.agentic.buildin.TextToolResult
import com.niki914.zafiro.chat.agentic.currentAgentControl
import com.niki914.zafiro.settings.RuntimeEnvironment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

class VideoGenBuiltin : TextResultBuiltinTool() {
    override val name = "video_generation"
    override val defaultEnabled = true
    override val description =
        "OpenAI-compatible Videos API at the current chat provider. For an explicit video request load video-generation. " +
        "Create one paid text-to-video job with approval, return its id immediately. Check status later, " +
        "then download the completed MP4 to videos/. Never resubmit an uncertain create or pass API keys."
    override val inputSchemaJson = """
        {"type":"object","required":["operation"],"additionalProperties":false,"properties":{
          "operation":{"type":"string","enum":["create","status","download"]},
          "prompt":{"type":"string","minLength":1,"maxLength":4000},
          "model":{"type":"string","description":"Video model at this provider. Defaults to sora-2."},
          "seconds":{"type":"integer","enum":[4,8,12]},
          "size":{"type":"string","enum":["720x1280","1280x720","1024x1792","1792x1024"]},
          "id":{"type":"string","description":"Job id from create for status or download."},
          "ui_intent":{"type":"string"}
        }}
    """.trimIndent()

    override suspend fun invokeText(request: BuiltinToolRequest): TextToolResult {
        val args = parseScreenObject(request.argumentsJson)?.let(::parseVideoRequest)
            ?: return invalidArguments("Use create with prompt, or status/download with id.")
        val agent = currentAgentControl() as? Agent
            ?: return TextToolResult.failure("NO_CHAT", "Use video generation inside a chat.")
        val config = RuntimeEnvironment.requireSettingsGateway().readLlmConfig(
            configId = agent.boundConfigId.takeIf { it.isNotBlank() },
        )
        val endpoint = videoEndpoint(config.endpoint)
        if (endpoint == null || config.apiKey.isBlank() || config.apiKey.any { it.code !in 33..126 }) {
            return TextToolResult.failure("VIDEO_CONFIG", "Configure a compatible HTTPS provider with an API key.")
        }
        val transport = if (config.proxy.isBlank()) client else withContext(Dispatchers.IO) {
            val uri = runCatching { java.net.URI(config.proxy.trim()) }.getOrNull()
            val type = when (uri?.scheme?.lowercase()) {
                "http" -> Proxy.Type.HTTP
                "socks", "socks5" -> Proxy.Type.SOCKS
                else -> null
            }
            if (type == null || uri == null || uri.host.isNullOrBlank() || uri.userInfo != null ||
                uri.port !in -1..65535 || uri.port == 0) return@withContext null
            val defaultPort = if (type == Proxy.Type.HTTP) 80 else 1080
            val address = InetSocketAddress(uri.host, uri.port.takeIf { it > 0 } ?: defaultPort)
            client.newBuilder().proxy(Proxy(type, address)).build()
        } ?: return TextToolResult.failure("VIDEO_PROXY", "Use an HTTP or SOCKS proxy without embedded credentials.")
        if (args is VideoRequest.Create) {
            val decision = agent.decideApproval(ApprovalRequest.ToolExecution(
                toolName = name, ruleName = "Paid video generation", matchedPattern = endpoint.host,
                command = "${endpoint.host} • ${args.model} • ${args.seconds} s • ${args.size}\n${args.prompt}",
            ))
            if (decision != ApprovalDecision.Allow) {
                return TextToolResult.failure("CONFIRM_DENIED", "Video generation not approved.")
            }
        }
        return withContext(Dispatchers.IO) {
            val file = if (args is VideoRequest.Download) {
                val root = FileOperationSupport.defaultAnchorDir()
                    ?: return@withContext TextToolResult.failure("NO_STORAGE", "Workspace unavailable.")
                val output = videoDestination(root)
                    ?: return@withContext TextToolResult.failure("NO_STORAGE", "Invalid video directory.")
                val policy = ToolExecutionPreflight().evaluate(output.absolutePath, name)
                if (!policy.allowed) return@withContext TextToolResult.failure(policy.code, policy.reason)
                output
            } else null
            requestVideo(transport, endpoint, config.apiKey, args, file)
        }
    }

    private companion object {
        // A create may be billable even if the connection breaks before a job ID arrives.
        val client by lazy {
            OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
                .retryOnConnectionFailure(false).readTimeout(40, TimeUnit.SECONDS)
                .callTimeout(100, TimeUnit.SECONDS).build()
        }
    }
}

internal sealed interface VideoRequest {
    data class Create(val prompt: String, val model: String, val seconds: Int, val size: String) : VideoRequest
    data class Status(val id: String) : VideoRequest
    data class Download(val id: String) : VideoRequest
}

private val jobId = Regex("[A-Za-z0-9_-]{1,160}")
private val modelId = Regex("[A-Za-z0-9][A-Za-z0-9_.:/-]{0,127}")
private val dimensions = setOf("720x1280", "1280x720", "1024x1792", "1792x1024")
private val jobStates = setOf("queued", "in_progress", "completed", "failed", "cancelled", "canceled", "expired")

internal fun parseVideoRequest(args: JsonObject): VideoRequest? {
    fun string(key: String) = (args[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
    val op = string("operation")
    val fields = if (op == "create") setOf("prompt", "model", "seconds", "size") else setOf("id")
    if (args.keys.any { it !in fields && it != "operation" && it != "ui_intent" }) return null
    if (op == "create") {
        val prompt = string("prompt")?.takeIf { it.length in 1..4000 } ?: return null
        val model = if ("model" in args) string("model") ?: return null else "sora-2"
        val seconds = if ("seconds" in args) (args["seconds"] as? JsonPrimitive)?.intOrNull ?: return null else 4
        val size = if ("size" in args) string("size") ?: return null else "1280x720"
        if (!modelId.matches(model) || seconds !in listOf(4, 8, 12) || size !in dimensions) return null
        return VideoRequest.Create(prompt, model, seconds, size)
    }
    val id = string("id")?.takeIf(jobId::matches) ?: return null
    return when (op) {
        "status" -> VideoRequest.Status(id)
        "download" -> VideoRequest.Download(id)
        else -> null
    }
}

internal fun videoEndpoint(endpoint: String): HttpUrl? {
    val base = endpoint.trim().toHttpUrlOrNull() ?: return null
    if (!base.isHttps || base.username.isNotEmpty() || base.password.isNotEmpty() || base.query != null ||
        base.fragment != null) return null
    val path = base.encodedPath.trimEnd('/')
    val suffix = listOf("/chat/completions", "/responses", "/videos").firstOrNull { path.endsWith(it) }
    val prefix = if (suffix == null) path else path.removeSuffix(suffix)
    return base.newBuilder().encodedPath(prefix.ifEmpty { "/v1" } + "/videos").build()
}

internal fun videoDestination(files: File): File? {
    val directory = File(files.canonicalFile, "videos")
    if (directory.canonicalFile != directory || !directory.isDirectory && !directory.mkdirs()) return null
    return File(directory, "video-${UUID.randomUUID()}.mp4")
}

internal suspend fun requestVideo(
    client: OkHttpClient, endpoint: HttpUrl, key: String, args: VideoRequest, output: File?,
): TextToolResult {
    val builder = Request.Builder().header("Authorization", "Bearer $key")
    when (args) {
        is VideoRequest.Create -> builder.url(endpoint).post(
            MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("prompt", args.prompt).addFormDataPart("model", args.model)
                .addFormDataPart("size", args.size).addFormDataPart("seconds", args.seconds.toString()).build()
        )
        is VideoRequest.Status -> builder.url(endpoint.newBuilder().addPathSegment(args.id).build())
        is VideoRequest.Download -> builder.url(endpoint.newBuilder().addPathSegment(args.id).addPathSegment("content").build())
    }
    val failure = TextToolResult.failure("VIDEO_UNCONFIRMED", if (args is VideoRequest.Create)
        "Job not confirmed. Check the provider before retrying to avoid a duplicate charge."
        else "Invalid or unavailable video response.")
    return suspendCancellableCoroutine { cont ->
        val call = client.newCall(builder.build())
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { cont.resume(failure) }

            override fun onResponse(call: Call, response: Response) {
                val result = try {
                    response.use {
                        when {
                            !it.isSuccessful -> TextToolResult.failure("VIDEO_HTTP_${it.code}",
                                "Videos API HTTP ${it.code}. Check provider support, permissions and job status. Do not auto-retry.")
                            args is VideoRequest.Download -> saveMp4(it, requireNotNull(output), call)
                            else -> jobResult(it, (args as? VideoRequest.Status)?.id)
                        }
                    }
                } catch (_: Exception) { failure }
                cont.resume(result)
            }
        })
    }
}

// Never expose raw API errors, signed URLs, prompt echoes or provider-controlled filenames to the model.
private fun jobResult(response: Response, expected: String?): TextToolResult {
    val body = requireNotNull(response.body)
    require(!body.source().request(64 * 1024L + 1))
    val data = requireNotNull(parseScreenObject(body.string()))
    val id = requireNotNull(data.text("id")?.takeIf(jobId::matches))
    require(expected == null || id == expected)
    val state = requireNotNull(data.text("status")?.takeIf { it in jobStates })
    val percent = (data["progress"] as? JsonPrimitive)?.intOrNull?.takeIf { it in 0..100 }
    return TextToolResult.success(buildJsonObject {
        put("id", id)
        put("status", state)
        if (percent != null) put("progress", percent)
    }.toString())
}

private fun saveMp4(response: Response, output: File, call: Call): TextToolResult {
    val body = requireNotNull(response.body)
    val size = body.contentLength()
    val limit = 128L * 1024 * 1024
    require(response.code == 200 && size <= limit && output.canonicalFile == output && !output.exists())
    val source = body.source()
    require(source.request(12) && source.peek().readByteArray(8).copyOfRange(4, 8).decodeToString() == "ftyp")
    val part = File.createTempFile("download-", ".part", output.parentFile)
    try {
        var written = 0L
        part.outputStream().use { stream ->
            val buffer = ByteArray(64 * 1024)
            while (!call.isCanceled()) {
                val n = source.read(buffer)
                if (n < 0) break
                written += n
                require(written <= limit)
                stream.write(buffer, 0, n)
            }
        }
        require(!call.isCanceled() && written >= 12 && (size < 0 || written == size))
        Files.move(part.toPath(), output.toPath())
        return TextToolResult.success(buildJsonObject {
            put("path", output.absolutePath)
            put("bytes", written)
        }.toString())
    } finally {
        part.delete()
    }
}
