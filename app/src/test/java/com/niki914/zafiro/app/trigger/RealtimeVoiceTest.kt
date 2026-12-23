// 保护：仅将文字发送到当前 HTTPS 配置，阻止凭据泄露、音频重放与跨会话工具调用。
package com.niki914.zafiro.app.trigger

import java.net.Proxy
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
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

    @Test fun untaggedProviderCanSpeakButCannotLeaveTheSocketReusable() {
        val stream = RealtimeStream()
        val event = stream.parse("""{"type":"response.output_audio.delta","delta":"AQI="}""")
        assertArrayEquals(byteArrayOf(1, 2), (event as RealtimeEvent.Audio).pcm)
        assertEquals(RealtimeEvent.End, stream.parse("""{"type":"response.done","response":{"status":"completed"}}"""))
        assertNull(stream.completed)
    }

    @Test fun invalidPcmAndIncompleteHandoffsFailClosed() {
        val stream = RealtimeStream()
        for (data in listOf("AA==", "garbage?", "")) {
            assertEquals(RealtimeEvent.Error, stream.parse("""{"type":"response.output_audio.delta","delta":"$data"}"""))
        }
        assertEquals(RealtimeEvent.Error, stream.parse(done("old").replace("completed", "cancelled")))
        assertEquals(RealtimeEvent.Ignore, stream.parse("""{"type":"response.function_call_arguments.done"}"""))
    }

    @Test fun oldAudioAndLateHandoffCannotEnterNextAnswer() {
        val stream = RealtimeStream("old")
        stream.parse(created("new"))
        assertEquals(RealtimeEvent.Ignore, stream.parse("""{"type":"response.audio.delta","response_id":"old","delta":"AQI="}"""))
        assertEquals(RealtimeEvent.Ignore, stream.parse(done("old")))
        assertEquals(RealtimeEvent.Words("hi"), stream.parse("""{"type":"response.audio_transcript.delta","response_id":"new","delta":"hi"}"""))
    }

    @Test fun questionsWithoutPunctuationRouteToVoiceAndCommandsStayWithTools() {
        assertTrue(realtimeQuestion("как у тебя дела"))
        assertTrue(realtimeQuestion("What time is it"))
        assertFalse(realtimeQuestion("открой приложение"))
    }

    private fun created(id: String) = """{"type":"response.created","response":{"id":"$id"}}"""
    private fun done(id: String) = """{"type":"response.done","response":{"id":"$id","status":"completed","output":[{"type":"function_call","name":"handoff"}]}}"""

    private val sockets = mutableListOf<WebSocket>()
    private val cancelled = mutableListOf<WebSocket>()
    private val transport = RealtimeTransport()
    private var sequence = 0
    private var silent = false
    private var refusalAfterAudio = false
    private val factory = object : WebSocket.Factory {
        override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket = object : WebSocket {
            override fun request() = request
            override fun queueSize() = 0L
            override fun send(bytes: ByteString) = false
            override fun send(text: String): Boolean {
                val id = (++sequence).toString()
                listener.onMessage(this, created(id))
                if (request.header("Authorization") == "Bearer denied") {
                    if (refusalAfterAudio) listener.onMessage(this,
                        """{"type":"response.audio.delta","response_id":"$id","delta":"AQI="}""")
                    listener.onMessage(this, """{"type":"error","error":{"code":"rate_limit_exceeded"}}""")
                } else if (!silent) listener.onMessage(this, done(id))
                return true
            }
            override fun close(code: Int, reason: String?) = true
            override fun cancel() { cancelled.add(this) }
        }.also { sockets.add(it) }
    }

    private suspend fun askWithReserve(profile: String) = transport.exchangeWithKeys(
        factory, profile, "", "marin", "https://$profile.example", "model",
        listOf("denied", "available"), realtimeMessage("question", "marin")
    ) { next ->
        next()
        if (next() is RealtimeEvent.Audio) next()
        RealtimeReply.Handoff
    }

    @Test fun socketRejectionBeforeAudioTriesNextKeyAndKeepsThatSocket() = runTest {
        repeat(2) { assertEquals(RealtimeReply.Handoff, askWithReserve("before")) }
        assertEquals(listOf("Bearer denied", "Bearer available"), sockets.map { it.request().header("Authorization") })
    }

    @Test fun providerErrorAfterAudioCannotReplayTheQuestion() = runTest {
        refusalAfterAudio = true
        assertEquals(RealtimeReply.Interrupted, askWithReserve("after"))
        assertEquals(1, sockets.size)
    }

    private suspend fun ask(
        profile: String = "default", key: String = "token", model: String = "m", proxy: String = "", voice: String = "marin",
    ): RealtimeReply? {
        val request = realtimeRequest("https://voice.example", model, key)!!
        return transport.exchange(factory, request, profile, proxy, voice, realtimeMessage("question", voice)) { next ->
            assertEquals(RealtimeEvent.Ignore, next())
            if (next() == RealtimeEvent.Handoff) RealtimeReply.Handoff else null
        }
    }

    @Test fun completedTurnsReuseSocketUntilServiceStops() = runBlocking {
        repeat(2) { assertEquals(RealtimeReply.Handoff, ask()) }
        transport.close()
        assertEquals(sockets.single(), cancelled.single())
        assertNull(ask())
    }

    @Test fun changingProfileCredentialsOrRoutingRequiresANewHandshake() = runBlocking {
        ask()
        ask(key = "rotated")
        ask(profile = "alt", key = "rotated")
        ask(profile = "alt", key = "rotated", model = "second")
        ask(profile = "alt", key = "rotated", model = "second", proxy = "http://localhost")
        ask(profile = "alt", key = "rotated", model = "second", proxy = "http://localhost", voice = "cedar")
        assertEquals(6, sockets.size)
        assertEquals(sockets.dropLast(1), cancelled)
    }

    @Test fun cancellationDiscardsTheInflightSocketEvenAfterWarmReuse() = runBlocking {
        ask()
        silent = true
        launch(start = CoroutineStart.UNDISPATCHED) { ask() }.cancelAndJoin()
        assertEquals(sockets.single(), cancelled.single())
        silent = false
        assertEquals(RealtimeReply.Handoff, ask())
        assertEquals(2, sockets.size)
    }

    @Test fun playbackReferenceGrowsWithoutResettingBargeIn() {
        val playback = PlaybackReference("Hello")
        playback.update("Hello world, привет")
        assertTrue(playback.matchesSpeech("world привет"))
        assertFalse(BargeIn(true).accepts(playback, "hello world", true))
    }
}
