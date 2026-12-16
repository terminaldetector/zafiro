package com.niki914.zafiro.chat.agentic.buildin.impl

import com.niki914.zafiro.chat.agentic.image.ImageFormat
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class ImageGenError(val code: String) : IOException(code)

internal class ImageGenArgs private constructor(val prompt: String, private val modelId: String?, val size: String) {
    fun model(router: Boolean) = modelId ?: if (router) "google/gemini-2.5-flash-image" else "gpt-image-1"

    fun routerBody() = buildJsonObject {
        put("model", model(true))
        put("messages", buildJsonArray {
            add(buildJsonObject {
                put("role", "user")
                put("content", prompt)
            })
        })
        put("modalities", buildJsonArray {
            add(JsonPrimitive("image"))
            add(JsonPrimitive("text"))
        })
        val ratio = when (size) {
            "1024x1024" -> "1:1"
            "1024x1536" -> "2:3"
            "1536x1024" -> "3:2"
            "1024x1792" -> "9:16"
            "1792x1024" -> "16:9"
            else -> null
        }
        if (ratio != null) put("image_config", buildJsonObject { put("aspect_ratio", ratio) })
    }

    fun body() = buildJsonObject {
        val model = model(false)
        put("prompt", prompt)
        put("model", model)
        put("n", 1)
        if (size != "auto") put("size", size)
        // GPT Image always returns base64 and rejects the older response_format parameter.
        if (!model.substringAfterLast('/').startsWith("gpt-image-")) put("response_format", "b64_json")
    }

    companion object {
        private val models = Regex("[a-zA-Z0-9][a-zA-Z0-9._:/-]{0,127}")
        private val sizes = setOf("auto", "1024x1024", "1536x1024", "1024x1536", "1792x1024", "1024x1792")
        private val fields = setOf("prompt", "model", "size", "ui_intent")
        fun parse(raw: String): ImageGenArgs? {
            if (raw.length > 100_000) return null
            val obj = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return null
            if (obj.any { (key, value) -> key !in fields || value !is JsonPrimitive || !value.isString }) return null
            val prompt = obj.text("prompt")?.takeIf { it.length in 1..16_000 } ?: return null
            val model = if ("model" in obj) obj.text("model") ?: return null else null
            val size = obj.text("size") ?: "auto"
            if ((model != null && !models.matches(model)) || size !in sizes) return null
            return ImageGenArgs(prompt, model, size)
        }
    }
}

internal fun imageGenEndpoint(raw: String): HttpUrl? {
    val url = raw.toHttpUrlOrNull() ?: return null
    if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() ||
        url.query != null || url.fragment != null) return null
    if (url.host == "openrouter.ai") return url.newBuilder().encodedPath("/api/v1/chat/completions").build()
    val path = url.encodedPath.trimEnd('/')
    val suffix = listOf("/chat/completions", "/responses", "/messages", "/images/generations")
        .firstOrNull { path.endsWith(it) }
    val base = if (suffix == null) path else path.removeSuffix(suffix)
    return url.newBuilder().encodedPath(base.ifEmpty { "/v1" } + "/images/generations").build()
}

internal object ImageGenApi {
    private val client by lazy {
        OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).readTimeout(4, TimeUnit.MINUTES)
            .callTimeout(5, TimeUnit.MINUTES).build()
    }

    private fun withProxy(raw: String): OkHttpClient {
        if (raw.isBlank()) return client
        val uri = URI(raw.trim())
        val type = when (uri.scheme?.lowercase()) {
            "http", "https" -> Proxy.Type.HTTP
            "socks", "socks5" -> Proxy.Type.SOCKS
            else -> throw ImageGenError("INVALID_PROXY")
        }
        val address = InetSocketAddress(uri.host ?: throw ImageGenError("INVALID_PROXY"),
            uri.port.takeIf { it > 0 } ?: 80)
        return client.newBuilder().proxy(Proxy(type, address)).build()
    }

    suspend fun generate(endpoint: HttpUrl, key: String, proxy: String, args: ImageGenArgs): ByteArray {
        return generate(withProxy(proxy), endpoint, key, args)
    }

    internal suspend fun generate(http: OkHttpClient, endpoint: HttpUrl, key: String, args: ImageGenArgs): ByteArray {
        val router = endpoint.host == "openrouter.ai"
        val body = if (router) args.routerBody() else args.body()
        val request = Request.Builder().url(endpoint)
            .header("Authorization", "Bearer $key")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        val response = http.fetch(request, 17 * 1024 * 1024)
        val item = firstImage(response, router)
        val inline = if (router) {
            val data = (item["image_url"] as? JsonObject)?.text("url") ?: throw ImageGenError("MISSING_IMAGE")
            if (!data.startsWith("data:image/")) throw ImageGenError("INVALID_IMAGE")
            ImageFormat.stripDataUrlPrefix(data)
        } else item.text("b64_json")
        inline?.let {
            if (it.length > 4 * (ImageFormat.MAX_IMAGE_BYTES / 3)) throw ImageGenError("IMAGE_TOO_LARGE")
            return Base64.getDecoder().decode(it)
        }
        val url = item.text("url")?.toHttpUrlOrNull() ?: throw ImageGenError("MISSING_IMAGE")
        return http.fetch(downloadRequest(endpoint, url), ImageFormat.MAX_IMAGE_BYTES)
    }

    private fun firstImage(bytes: ByteArray, router: Boolean): JsonObject {
        val root = Json.parseToJsonElement(bytes.decodeToString()) as? JsonObject
        if (router) {
            val choice = (root?.get("choices") as? JsonArray)?.firstOrNull() as? JsonObject
            val message = choice?.get("message") as? JsonObject
            return (message?.get("images") as? JsonArray)?.firstOrNull() as? JsonObject
                ?: throw ImageGenError("MISSING_IMAGE")
        }
        return (root?.get("data") as? JsonArray)?.firstOrNull() as? JsonObject
            ?: throw ImageGenError("MISSING_IMAGE")
    }

    internal fun downloadRequest(endpoint: HttpUrl, url: HttpUrl): Request {
        val sameOrigin = url.host == endpoint.host && url.port == endpoint.port
        val azure = url.host.endsWith(".blob.core.windows.net") && url.port == 443
        if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() || (!sameOrigin && !azure)) {
            throw ImageGenError("UNTRUSTED_IMAGE_URL")
        }
        return Request.Builder().url(url).get().build()
    }

    private suspend fun OkHttpClient.fetch(request: Request, limit: Int): ByteArray =
        suspendCancellableCoroutine { continuation ->
            val call = newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(ImageGenError("IMAGE_TRANSPORT_FAILED"))
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        val bytes = response.use {
                            if (!it.isSuccessful) throw ImageGenError("IMAGE_HTTP_${it.code}")
                            val body = it.body ?: throw ImageGenError("MISSING_IMAGE")
                            if (body.contentLength() > limit || body.source().request(limit + 1L)) {
                                throw ImageGenError("IMAGE_TOO_LARGE")
                            }
                            body.bytes()
                        }
                        continuation.resume(bytes)
                    } catch (error: Exception) {
                        continuation.resumeWithException(error)
                    }
                }
            })
        }
}
