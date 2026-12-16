package com.niki914.zafiro.app.mesh

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import kotlin.random.Random

internal class MeshRelay(
    private val scope: CoroutineScope,
    url: String,
    room: String,
    private val frame: (String) -> Unit,
    private val ready: (Boolean) -> Unit,
    private val client: OkHttpClient = http,
) {
    private companion object {
        val http = OkHttpClient.Builder().pingInterval(20, TimeUnit.SECONDS)
            .followRedirects(false).followSslRedirects(false).build()
    }

    private val request = Request.Builder().url(url.also { require(validRelay(it)) })
        .header("Authorization", "Bearer $room").build()
    private var socket: WebSocket? = null
    private var attempts = 0
    private var closed = false

    fun start() {
        if (closed) return
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                scope.launch {
                    if (socket === webSocket) {
                        attempts = 0
                        ready(true)
                    }
                }
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (text.length in 1..49152) scope.launch { if (socket === webSocket) frame(text) }
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                retry(webSocket)
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = retry(webSocket)
        })
    }

    private fun retry(ws: WebSocket) {
        scope.launch {
            if (socket !== ws || closed) return@launch
            socket = null
            ready(false)
            delay((2000L shl minOf(4, attempts++)) + Random.nextLong(500))
            start()
        }
    }

    fun send(frame: String) { socket?.send(frame) }
    fun close() {
        closed = true
        socket?.cancel()
        socket = null
    }
}
