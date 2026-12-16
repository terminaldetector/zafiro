package com.niki914.zafiro.app.mesh

import android.content.Context
import android.content.Intent
import com.niki914.xposed.api.util.ContextProvider
import com.niki914.zafiro.chat.meshDialogue
import com.niki914.zafiro.settings.RuntimeEnvironment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal object Mesh {
    private val current = MutableStateFlow(MeshState())
    val state = current.asStateFlow()
    @Volatile private var session: MeshSession? = null

    fun newSecret() = MeshWire.newSecret()
    fun roomId(secret: String) = MeshWire.roomId(secret)

    @Synchronized
    fun connect(url: String, secret: String, name: String, local: Boolean, bluetooth: Boolean) {
        if (session != null) return
        if (!MeshWire.validName(name) || roomId(secret).isEmpty() ||
            (if (url.isBlank()) !local && !bluetooth else !validRelay(url))
        ) {
            current.value = MeshState(error = "invalid")
            return
        }
        try {
            val app = checkNotNull(ContextProvider.awaitIfAvailable())
            current.value = MeshState(connecting = true)
            session = MeshSession(app, url, secret, name, local, bluetooth)
            app.startForegroundService(Intent(app, MeshService::class.java))
        } catch (_: Exception) {
            stop("service")
        }
    }

    @Synchronized fun start() = session?.also { it.start() }

    @Synchronized fun publish(owner: MeshSession, value: MeshState) {
        if (session === owner) current.value = value
    }

    @Synchronized fun stop(error: String = "", owner: MeshSession? = null) {
        if (owner != null && owner !== session) return
        val old = session
        session = null
        old?.close()
        current.value = MeshState(error = error)
    }

    fun disconnect() {
        stop()
        ContextProvider.awaitIfAvailable()?.let { it.stopService(Intent(it, MeshService::class.java)) }
    }
    fun claim() { session?.runOnNode { claim() } }
    fun accept(id: String) { session?.runOnNode { decide(id, true) } }
    fun reject(id: String) { session?.runOnNode { decide(id, false) } }
    fun send(peer: String, kind: String, text: String, effort: String = "") {
        session?.runOnNode { send(peer, kind, text, effort) }
    }
}

internal class MeshSession(
    private val app: Context, private val url: String, private var secret: String,
    private val name: String, private val local: Boolean, private val bluetooth: Boolean,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private var relay: MeshRelay? = null
    private var lan: MeshLan? = null
    private var ble: MeshBle? = null
    private var node: MeshNode? = null
    private val frames = Channel<Pair<String, String>>(128)
    private fun input(channel: String): (String) -> Unit = { frames.trySend(it to channel) }
    private fun link(channel: String): (Boolean) -> Unit = { up -> runOnNode { link(channel, up) } }

    fun runOnNode(action: MeshNode.() -> Unit) {
        scope.launch { node?.action() }
    }

    fun start() {
        scope.launch {
            if (node != null) return@launch
            try {
                val wire = MeshWire(secret, name)
                secret = ""
                val active = MeshNode(wire, scope, ::route, { text ->
                    flow {
                        val config = RuntimeEnvironment.awaitSettingsGateway().readLlmConfig()
                        emitAll(meshDialogue(config, text))
                    }
                }, { Mesh.publish(this@MeshSession, it) })
                node = active
                Mesh.publish(this@MeshSession, active.state)
                if (url.isNotEmpty()) {
                    relay = MeshRelay(scope, url, wire.room, input("relay"), link("relay"))
                    relay?.start()
                }
                if (local) {
                    lan = MeshLan(app, input("lan"), link("lan"))
                    lan?.start()
                }
                if (bluetooth) {
                    ble = MeshBle(app, input("ble"), link("ble"))
                    ble?.start()
                }
                launch { for ((frame, via) in frames) active.receive(frame, via) }
                launch {
                    while (isActive) {
                        val label = runCatching {
                            withTimeoutOrNull(5000) {
                                val config = RuntimeEnvironment.awaitSettingsGateway().readLlmConfig()
                                config.model + config.thinkingLevel.takeIf { it.isNotBlank() }?.let { " · effort=$it" }.orEmpty()
                            }
                        }.getOrNull()
                        active.advertise(label.orEmpty())
                        delay(30000)
                    }
                }
                while (isActive) {
                    delay(1000)
                    active.tick()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                Mesh.stop("service", this@MeshSession)
            }
        }
    }

    private fun route(frame: String, via: String) {
        if (via != "relay") relay?.send(frame)
        if (via != "lan") lan?.send(frame)
        ble?.send(frame)
    }

    fun close() {
        scope.launch {
            secret = ""
            frames.close()
            relay?.close()
            lan?.close()
            ble?.close()
            node = null
            scope.cancel()
        }
    }
}
