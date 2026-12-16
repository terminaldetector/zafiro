// 保护：收费任务不得重复提交，密钥和外部地址不得注入，错误响应不能作为视频保存。
package com.niki914.zafiro.chat.agentic.buildin.impl

import com.niki914.zafiro.chat.agentic.buildin.TextToolResult
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class VideoGenerationTest {
    private val endpoint = requireNotNull(videoEndpoint("https://example.test/gateway/v1/chat/completions"))

    private fun fake(reply: String, requests: MutableList<Request>, status: Int = 200) =
        OkHttpClient.Builder().addInterceptor {
            requests += it.request()
            Response.Builder().request(it.request()).code(status).protocol(Protocol.HTTP_1_1)
                .message("test").body(reply.toResponseBody()).build()
        }.build()

    @Test fun rejectsProviderOverridesInvalidCostParametersAndPathTraversal() {
        for (json in listOf(
            """{"operation":"create","prompt":"task","api_key":"override"}""",
            """{"operation":"create","prompt":"task","seconds":120}""",
            """{"operation":"download","id":"../../private"}""",
            """{"operation":"status","id":"id","url":"https://other.example"}""",
        )) assertNull(parseVideoRequest(requireNotNull(parseScreenObject(json))))
        assertNull(videoEndpoint("http://example.test/v1"))
        assertNull(videoEndpoint("https://example.test/v1?key=private"))
    }

    @Test fun createUsesMultipartOnceAndOnlyReturnsPublicJobFields() = runBlocking {
        val requests = mutableListOf<Request>()
        val client = fake("""{"id":"video_1","status":"queued","note":"secret"}""", requests)
        val job = VideoRequest.Create("rain", "sora-2", 4, "1280x720")
        val result = requestVideo(client, endpoint, "private", job, null)
        val request = requests.single()
        assertEquals("https://example.test/gateway/v1/videos", request.url.toString())
        assertEquals("POST", request.method)
        assertEquals("Bearer private", request.header("Authorization"))
        val body = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
        assertTrue("rain" in body && "sora-2" in body && "1280x720" in body)
        assertFalse("private" in body)
        assertEquals("""{"id":"video_1","status":"queued"}""", result.payload)
    }

    @Test fun jobStatusRejectsOtherIdsAndDoesNotEchoProviderErrors() = runBlocking {
        val requests = mutableListOf<Request>()
        val job = VideoRequest.Status("video_1")
        val client = fake("""{"id":"video_2","status":"completed"}""", requests)
        assertEquals(TextToolResult.Status.Failure, requestVideo(client, endpoint, "private", job, null).status)
        val error = requestVideo(fake("private", requests, 401), endpoint, "private", job, null)
        assertEquals("VIDEO_HTTP_401", error.code)
        assertFalse(error.toString().contains("private"))
    }

    @Test fun downloadRejectsNonVideoAndSymlinkEscapesThenSavesAuthenticatedContent() = runBlocking {
        val root = Files.createTempDirectory("video")
        try {
            val folder = root.resolve("videos")
            Files.createSymbolicLink(folder, root.parent)
            assertNull(videoDestination(root.toFile()))
            Files.delete(folder)
            val output = requireNotNull(videoDestination(root.toFile()))
            val job = VideoRequest.Download("video_1")
            val requests = mutableListOf<Request>()
            val invalid = requestVideo(fake("not a video page", requests), endpoint, "secret", job, output)
            assertEquals(TextToolResult.Status.Failure, invalid.status)
            assertFalse(output.exists())
            val sample = "\u0000\u0000\u0000\u0018ftypisom0000"
            val success = requestVideo(fake(sample, requests), endpoint, "secret", job, output)
            assertEquals(TextToolResult.Status.Success, success.status)
            assertEquals(sample, output.readText())
            assertEquals("/gateway/v1/videos/video_1/content", requests.last().url.encodedPath)
            assertEquals("Bearer secret", requests.last().header("Authorization"))
        } finally {
            Files.deleteIfExists(root.resolve("videos").takeIf { Files.isSymbolicLink(it) } ?: root.resolve("absent"))
            root.toFile().deleteRecursively()
        }
    }
}
