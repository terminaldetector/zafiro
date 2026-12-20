package com.niki914.zafiro.app.trigger

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

// Main-dispatcher only. Interruption revokes the old reply's right to speak, not its computation.
internal class VoiceRequests {
    private class Request(val ticket: Long, val text: String, val restricted: Boolean, val update: ((String) -> Boolean)?)
    private val requests = Channel<Request>(8)
    private var latest = 0L
    private var pending = 0
    val busy get() = pending > 0
    val generation get() = latest
    var interruptions = 0L
        private set
    var answering = false
        private set

    fun enqueue(text: String, restricted: Boolean = false, update: ((String) -> Boolean)? = null): Boolean {
        val item = Request(++latest, text, restricted, if (restricted) null else update)
        pending++
        // An immediate dispatcher can complete the new request inside trySend.
        val wasAnswering = answering
        answering = true
        if (requests.trySend(item).isSuccess) return true
        answering = wasAnswering
        pending--
        latest--
        return false
    }

    fun interrupt() {
        latest++
        interruptions++
        answering = false
    }

    fun start(scope: CoroutineScope, process: suspend CoroutineScope.(String, Long, Boolean, ((String) -> Boolean)?) -> Unit) {
        repeat(3) {
            scope.launch {
                for (item in requests) {
                    try {
                        coroutineScope { process(item.text, item.ticket, item.restricted, item.update) }
                    } finally {
                        if (item.ticket == latest) answering = false
                        pending--
                    }
                }
            }
        }
    }
}
