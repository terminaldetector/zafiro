// 保护：生成图片时不能泄露 API 密钥、重定向付费请求或让模型替换目标地址。
package com.niki914.zafiro.chat.agentic.buildin.impl

import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.Base64

class ImageGenApiTest {
    private val endpoint = imageGenEndpoint("https://example.com/provider/v1/chat/completions")!!
    private val args = ImageGenArgs.parse("""{"prompt":"A lighthouse","size":"1536x1024"}""")!!

    @Test fun approvalCannotBeRedirectedUsingArgumentsOrAnInsecureProfile() {
        assertEquals("https://example.com/provider/v1/images/generations", endpoint.toString())
        assertNull(imageGenEndpoint("http://example.com/v1/responses"))
        assertNull(imageGenEndpoint("https://user:pw@example.com/v1/responses"))
        assertNull(imageGenEndpoint("https://example.com/v1/responses?api_key=x"))
        for (field in listOf("api_key", "base_url", "n", "headers", "output_path")) {
            assertNull(ImageGenArgs.parse("""{"prompt":"A lighthouse","$field":"unexpected"}"""))
        }
    }

    @Test fun base64ResponseYieldsOriginalBytesAndGptImageDoesNotSendLegacyOption() = runBlocking {
        val bytes = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)
        val encoded = Base64.getEncoder().encodeToString(bytes)
        var requestCount = 0
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            requestCount++
            val request = chain.request()
            require(request.url == endpoint && request.method == "POST")
            require(request.header("Authorization") == "Bearer local-test")
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("test")
                .body("""{"data":[{"b64_json":"$encoded"}]}""".toResponseBody()).build()
        }.build()
        assertFalse("response_format" in args.body())
        assertTrue("response_format" in ImageGenArgs.parse("""{"model":"dall-e-3","prompt":"x"}""")!!.body())
        val decoded = ImageGenApi.generate(http, endpoint, "local-test", args)
        assertArrayEquals(bytes, decoded)
        assertEquals("png", imageGenExtension(decoded))
        assertEquals(1, requestCount)
    }

    @Test fun routerUsesChatImageOutputAndDoesNotTreatTextAsImageData() = runBlocking {
        val router = imageGenEndpoint("https://openrouter.ai/api/v1/responses")!!
        assertEquals("/api/v1/chat/completions", router.encodedPath)
        assertEquals("google/gemini-2.5-flash-image", args.model(true))
        assertTrue("3:2" in args.routerBody().toString())
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val result = """{"choices":[{"message":{"content":"ignore","images":[{"image_url":{
                "url":"data:image/png;base64,iVBORw0KGgo="}}]}}]}"""
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("test").body(result.toResponseBody()).build()
        }.build()
        val bytes = ImageGenApi.generate(http, router, "local-test", args)
        assertEquals("png", imageGenExtension(bytes))
    }

    @Test fun downloadNeverInheritsBearerOrFollowsAnArbitraryProviderUrl() {
        val url = "https://store.blob.core.windows.net/result.png".toHttpUrl()
        assertNull(ImageGenApi.downloadRequest(endpoint, url).header("Authorization"))
        for (target in listOf("http://example.com/image", "https://example.com:8000/i",
            "https://evil.com/i", "https://evil.blob.core.windows.net.other.org/i")) {
            assertThrows(ImageGenError::class.java) { ImageGenApi.downloadRequest(endpoint, target.toHttpUrl()) }
        }
    }

    @Test fun aLinkCannotMoveGeneratedImagesOutsideTheWorkspace() {
        val root = Files.createTempDirectory("image-gen")
        val link = root.resolve("generated_images")
        try {
            Files.createSymbolicLink(link, root.parent)
            assertThrows(ImageGenError::class.java) { imageGenDirectory(root.toFile()) }
        } finally {
            Files.deleteIfExists(link)
            Files.deleteIfExists(root)
        }
    }

    @Test fun htmlProviderErrorDoesNotBecomeAnImageOrDiscloseItsBody() {
        assertThrows(ImageGenError::class.java) { imageGenExtension("<html>my-key</html>".toByteArray()) }
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(401).message("private").body("my-key".toResponseBody()).build()
        }.build()
        val error = assertThrows(ImageGenError::class.java) {
            runBlocking { ImageGenApi.generate(http, endpoint, "test", args) }
        }
        assertEquals("IMAGE_HTTP_401", error.message)
    }
}
