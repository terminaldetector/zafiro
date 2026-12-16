package com.niki914.zafiro.app.trigger

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

// Main-dispatcher only. Interruption revokes the old reply's right to speak, not its computation.
internal class VoiceRequests {
    private class Request(val ticket: Long, val text: String)
    private val requests = Channel<Request>(8)
    private var latest = 0L
    private var pending = 0
    val busy get() = pending > 0
    val generation get() = latest

    fun enqueue(text: String): Boolean {
        val item = Request(++latest, text)
        pending++
        if (requests.trySend(item).isSuccess) return true
        pending--
        latest--
        return false
    }

    fun interrupt() { latest++ }

    fun start(scope: CoroutineScope, process: suspend CoroutineScope.(String, Long) -> Unit) {
        repeat(3) {
            scope.launch {
                for (item in requests) {
                    try {
                        coroutineScope { process(item.text, item.ticket) }
                    } finally {
                        pending--
                    }
                }
            }
        }
    }
}
