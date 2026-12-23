package com.niki914.zafiro.app.mesh

import android.content.Context
import android.content.Intent
import com.niki914.xposed.api.util.ContextProvider
import com.niki914.zafiro.api.AgentManager
import com.niki914.zafiro.chat.agentic.buildin.TextToolResult
import com.niki914.zafiro.chat.agentic.buildin.impl.MeshDevices
import com.niki914.zafiro.service.findService
import com.niki914.zafiro.chat.meshDialogue
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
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

internal object Mesh : MeshDevices {
    private val current = MutableStateFlow(MeshState())
    val state = current.asStateFlow()
    @Volatile private var session: MeshSession? = null

    fun newSecret() = MeshWire.newSecret()
    fun roomId(secret: String) = MeshWire.roomId(secret)

    @Synchronized
    fun connect(url: String, secret: String, name: String, local: Boolean, bluetooth: Boolean,
                role: MeshRole = MeshRole.Group, hub: String = "") {
        if (session != null) return
        if ((role == MeshRole.Device && !Regex("[0-9a-f]{24}").matches(hub)) ||
            !MeshWire.validName(name) || roomId(secret).isEmpty() ||
            (if (url.isBlank()) !local && !bluetooth else !validRelay(url))
        ) {
            current.value = MeshState(error = "invalid")
            return
        }
        try {
            val app = checkNotNull(ContextProvider.awaitIfAvailable())
            current.value = MeshState(connecting = true, role = role)
            session = MeshSession(app, url, secret, name, local, bluetooth, role, hub)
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
    fun invite() = session?.invite()
    fun allowMedia(value: Boolean) { session?.runOnNode { allowMedia(value) } }

    override suspend fun invoke(owner: String, operation: String, target: String, value: String): TextToolResult {
        val active = session
        val snapshot = state.value
        if (owner.isBlank() || findService<AgentManager>()?.main?.conversation?.value?.id?.value != owner ||
            active == null || !snapshot.connected || snapshot.role != MeshRole.Hub
        ) return TextToolResult.failure("NO_HUB", "Use the main chat on the single-agent Mesh coordinator.")
        if (operation == "list" && target.isEmpty() && value.isEmpty()) {
            return TextToolResult.success(buildJsonObject {
                for (id in snapshot.devices) put(id, snapshot.peers.getValue(id))
            }.toString())
        }
        val command = DeviceCommand.parse(operation)
        if (command == null || !command.valid(value) || (target != "*" && target !in snapshot.devices)) {
            return TextToolResult.failure("INVALID", "Check operation, value and device ID from list.")
        }
        val replies = active.request(target, command, value)
        if (replies.isEmpty()) return TextToolResult.failure("UNAVAILABLE", "No live targets or queue full.")
        return TextToolResult.success(buildJsonObject {
            replies.forEach { (id, reply) -> put(id, reply) }
        }.toString())
    }

    fun claim() { session?.runOnNode { claim() } }
    fun accept(id: String) { session?.runOnNode { decide(id, true) } }
    fun reject(id: String) { session?.runOnNode { decide(id, false) } }
    fun send(peer: String, kind: String, text: String, effort: String = "") {
        session?.runOnNode { send(peer, kind, text, effort) }
    }
}

internal class MeshSession(
    private val app: Context, private val url: String, @Volatile private var secret: String,
    private val name: String, private val local: Boolean, private val bluetooth: Boolean,
    private val role: MeshRole, private val hub: String,
) {
    private val dispatcher = Dispatchers.Default.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private var relay: MeshRelay? = null
    private var lan: MeshLan? = null
    private var ble: MeshBle? = null
    @Volatile private var node: MeshNode? = null
    private val frames = Channel<Pair<String, String>>(128)
    private fun input(channel: String): (String) -> Unit = { frames.trySend(it to channel) }
    private fun link(channel: String): (Boolean) -> Unit = { up -> runOnNode { link(channel, up) } }

    fun invite(): MeshInvite? {
        val active = node ?: return null
        val code = secret.takeIf { role != MeshRole.Device && it.isNotEmpty() } ?: return null
        return MeshInvite(code, url, local, bluetooth, if (role == MeshRole.Hub) active.wire.self else "",
            System.currentTimeMillis() + MeshInvite.LIFETIME)
    }

    suspend fun request(target: String, command: DeviceCommand, value: String): Map<String, String> =
        withContext(dispatcher) {
            val tickets = node?.takeIf { scope.isActive }?.request(target, command, value).orEmpty()
            val replies = mutableMapOf<String, String>()
            try {
                withTimeoutOrNull(if (command == DeviceCommand.Open) 51000L else 13000L) {
                    tickets.forEach { (id, ticket) -> replies[id] = ticket.await() }
                }
            } finally {
                tickets.values.forEach { it.cancel() }
            }
            tickets.mapValues { replies[it.key] ?: "timeout" }
        }

    fun runOnNode(action: MeshNode.() -> Unit) {
        scope.launch { node?.action() }
    }

    fun start() {
        scope.launch {
            if (node != null) return@launch
            try {
                val wire = MeshWire(secret, name)
                if (role == MeshRole.Device) secret = ""
                val active = MeshNode(wire, scope, ::route, { text ->
                    flow {
                        val config = RuntimeEnvironment.awaitSettingsGateway().readLlmConfig()
                        emitAll(meshDialogue(config, text))
                    }
                }, { Mesh.publish(this@MeshSession, it) }, role = role, hub = hub,
                    execute = { op, value -> app.performDeviceCommand(op, value) })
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
                if (role != MeshRole.Device) launch {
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
            node?.closeRequests()
            node = null
            scope.cancel()
        }
    }
}
