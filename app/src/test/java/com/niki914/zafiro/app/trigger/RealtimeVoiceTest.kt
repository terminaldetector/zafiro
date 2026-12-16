// 保护：仅将文字发送到当前 HTTPS 配置，阻止凭据泄露、音频重放与跨会话工具调用。
package com.niki914.zafiro.app.trigger

import java.net.Proxy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RealtimeVoiceTest {
    @Test fun endpointIsBoundToTheSelectedProfileAndRejectsCredentialsInUrls() {
        val request = realtimeRequest("https://voice.example:9443/prefix/v1/chat/completions", "gpt-realtime", "secret")!!
        assertEquals("https://voice.example:9443/prefix/v1/realtime?model=gpt-realtime", request.url.toString())
        assertEquals("Bearer secret", request.header("Authorization"))
        assertEquals("/v1/realtime", realtimeRequest("https://voice.example/v1/responses", "model", "k")!!.url.encodedPath)
        for (endpoint in listOf("http://voice.example", "https://user@voice.example", "https://voice.example/?x=1")) {
            assertNull(realtimeRequest(endpoint, "model", "secret"))
        }
        assertNull(realtimeRequest("https://voice.example", "m&test=1", "key"))
        assertNull(realtimeRequest("https://voice.example", "m", ""))
    }

    @Test fun explicitProxyMustBeSupportedInsteadOfSendingDirectly() {
        assertEquals(Proxy.Type.HTTP, realtimeProxy("http://127.0.0.1:8080")?.type())
        assertEquals(Proxy.Type.SOCKS, realtimeProxy("socks5://127.0.0.1")?.type())
        assertNull(realtimeProxy("http://user:password@127.0.0.1"))
        assertNull(realtimeProxy("file:///test"))
        assertNull(realtimeProxy("http://127.0.0.1:65537"))
    }

    @Test fun onlyTextGoesUpAndStreamingPcmIsRequested() {
        val message = realtimeMessage("Пример? \"Quoted\"", "marin")
        val root = Json.parseToJsonElement(message).jsonObject
        assertEquals("response.create", root.getValue("type").jsonPrimitive.content)
        val response = root.getValue("response").jsonObject
        val input = response.getValue("input").jsonArray.single().jsonObject
        assertEquals("input_text", input.getValue("content").jsonArray.single().jsonObject.getValue("type").jsonPrimitive.content)
        assertFalse(message.contains("input_audio"))
        val output = response.getValue("audio").jsonObject.getValue("output").jsonObject
        assertEquals("marin", output.getValue("voice").jsonPrimitive.content)
        assertEquals("24000", output.getValue("format").jsonObject.getValue("rate").jsonPrimitive.content)
    }

    @Test fun gaAudioAndTranscriptsStreamAndInvalidDataCannotPlay() {
        val event = realtimeEvent("""{"type":"response.output_audio.delta","delta":"AQI="}""")
        assertArrayEquals(byteArrayOf(1, 2), (event as RealtimeEvent.Audio).pcm)
        assertEquals(RealtimeEvent.Words("hi"), realtimeEvent("""{"type":"response.output_audio_transcript.delta","delta":"hi"}"""))
        for (data in listOf("AA==", "garbage?", "")) {
            assertEquals(RealtimeEvent.Error, realtimeEvent("""{"type":"response.output_audio.delta","delta":"$data"}"""))
        }
        assertEquals(RealtimeEvent.Error, realtimeEvent("""{"type":"response.done","response":{"status":"failed"}}"""))
        assertEquals(RealtimeEvent.End, realtimeEvent("""{"type":"response.done","response":{"status":"completed"}}"""))
    }

    @Test fun onlyCompletedHandoffCanRouteTheOriginalRequest() {
        val call = """{"type":"response.done","response":{"status":"completed","output":[{"type":"function_call","name":"handoff","arguments":"ignored"}]}}"""
        assertEquals(RealtimeEvent.Handoff, realtimeEvent(call))
        assertEquals(RealtimeEvent.Error, realtimeEvent(call.replace("completed", "cancelled")))
        assertEquals(RealtimeEvent.Ignore, realtimeEvent("""{"type":"response.function_call_arguments.done"}"""))
        assertTrue(realtimeQuestion("как у тебя дела"))
        assertTrue(realtimeQuestion("What time is it"))
        assertFalse(realtimeQuestion("открой приложение"))
    }

    @Test fun playbackReferenceGrowsWithoutResettingBargeIn() {
        val playback = PlaybackReference("Hello")
        playback.update("Hello world, привет")
        assertTrue(playback.matchesSpeech("world привет"))
        assertFalse(BargeIn(true).accepts(playback, "hello world", true))
    }
}
