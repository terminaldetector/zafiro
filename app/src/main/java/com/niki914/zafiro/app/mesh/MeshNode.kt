package com.niki914.zafiro.app.mesh

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

// All callbacks run on the session's serial dispatcher. No implicit grants across peers.
internal class MeshNode(
    val wire: MeshWire,
    private val scope: CoroutineScope,
    private val emit: (String, String) -> Unit,
    private val answer: (String) -> Flow<String>,
    private val publish: (MeshState) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
    private val role: MeshRole = MeshRole.Group,
    private val hub: String = "",
    private val execute: suspend (DeviceCommand, String) -> String = { _, _ -> "unavailable" },
) {
    private class Member(val peer: MeshPeer, val term: Long, val model: String, val time: Long)
    private class Pending(val peer: String, val frame: String, val start: Long, var last: Long)
    private class Request(val packet: Packet, val question: String)
    private class Assignment(
        val peer: String, val start: Long, var length: Int = 0,
        val result: CompletableDeferred<String>? = null, val deadline: Long = start + 900000,
    )
    private val members = linkedMapOf<String, Member>()
    private val outbox = linkedMapOf<String, Pending>()
    private val seen = linkedMapOf<String, Long>()
    private val routed = linkedMapOf<String, Long>()
    private val pending = linkedMapOf<String, Request>()
    private val assigned = linkedMapOf<String, Assignment>()
    private val context = mutableMapOf<String, String>()
    private var model = ""
    private var term = 0L
    private var running = 0
    private var lastHello = 0L
    private val self get() = wire.self
    private val leader get() = if (role == MeshRole.Device) hub else self
    var state = MeshState(self = self, coordinator = leader, connecting = true, role = role)
        private set

    private fun update(value: MeshState) {
        state = value
        publish(value)
    }

    fun fail(code: String) = update(state.copy(error = code))

    private fun elect() {
        val terms = members.mapValues { it.value.term } + (self to term)
        val winner = if (role != MeshRole.Group) leader else terms.keys.minWith(compareByDescending<String> { terms[it] }.thenBy { it })
        update(state.copy(coordinator = winner, peers = members.mapValues { it.value.peer.name },
            devices = members.filterValues { it.model == "device@$leader" }.keys,
            models = members.mapValues { it.value.model.takeUnless { name -> name.startsWith("device@") }.orEmpty() } +
                (self to model)))
    }

    fun allowMedia(value: Boolean) {
        if (role == MeshRole.Device) update(state.copy(allowMedia = value))
    }

    fun claim() {
        if (role != MeshRole.Group) return
        term = maxOf(term, members.values.maxOfOrNull { it.term } ?: 0L) + 1
        elect()
        hello()
    }

    fun advertise(label: String) {
        if (role == MeshRole.Device) return
        val next = label.filterNot { it.isISOControl() || it.category == CharCategory.FORMAT }.take(160)
        if (next == model) return
        model = next
        elect()
        hello()
    }

    private fun hello() {
        lastHello = clock()
        val label = if (role == MeshRole.Device) "device@$hub" else model
        emit(wire.encode(null, MeshWire.newId(), "hello", "$term:$label", "", lastHello), "")
    }

    fun link(kind: String, up: Boolean) {
        val next = when (kind) {
            "lan" -> state.copy(lan = up)
            "ble" -> state.copy(ble = up)
            else -> state.copy(wan = up)
        }
        val connected = next.lan || next.ble || next.wan
        update(next.copy(connected = connected, connecting = !connected,
            error = if (!up) kind else next.error.takeUnless { it == kind }.orEmpty()))
        if (up) hello()
    }

    private fun show(item: MeshItem) {
        val list = listOf(item) + state.inbox.filterNot { it.id == item.id }
        val keep = list.filter { it.pending }.map { it.id }.toSet()
        val regular = list.filterNot { it.pending }.take(64 - keep.size)
        update(state.copy(inbox = list.filter { it.id in keep || it in regular }))
    }

    private fun transmit(peer: MeshPeer, kind: String, text: String, reply: String = "", reliable: Boolean = true) {
        val now = clock()
        if (reliable && outbox.size >= 48) return fail("full")
        val id = MeshWire.newId()
        val frame = wire.encode(peer, id, kind, text, reply, now)
        if (reliable) outbox[id] = Pending(peer.id, frame, now, now)
        if (kind == "task" || kind == "status") assigned[id] = Assignment(peer.id, now)
        emit(frame, "")
        if (kind in setOf("task", "message", "context", "status", "result")) {
            show(MeshItem("out:$id", "→ ${peer.name} · #${reply.ifEmpty { id }.takeLast(6)}", text, kind))
        }
    }

    fun send(to: String, kind: String, text: String, effort: String = "") {
        if ((kind == "task" && role != MeshRole.Group) || kind !in setOf("task", "message", "context", "status") || text.isBlank() || text.length > 2000 ||
            effort !in setOf("", "low", "medium", "high") || (kind == "task" && state.coordinator != self)
        ) return fail("invalid")
        val targets = if (to == "*" && kind == "task") members.values.toList() else listOfNotNull(members[to])
        if (!state.connected || targets.isEmpty()) return fail("offline")
        if (outbox.size + targets.size > 32 || assigned.size + targets.size > 64) return fail("full")
        fail("")
        val value = if (kind == "task" && effort.isNotEmpty()) "[effort=$effort]\n$text" else text
        targets.forEach { transmit(it.peer, kind, value) }
    }

    fun tick() {
        val now = clock()
        if (members.entries.removeAll { now - it.value.time > 60000 }) {
            context.keys.retainAll(members.keys)
            elect()
        }
        if (state.connected && now - lastHello >= 15000) hello()
        seen.entries.removeAll { it.value < now }
        routed.entries.removeAll { it.value < now - 4500 }
        assigned.entries.removeAll { (id, job) ->
            if (now < job.deadline && job.result?.isCancelled != true) false else {
                outbox.remove(id)
                job.result?.complete("timeout")
                true
            }
        }
        pending.filterValues { now - it.packet.sent >= (if (it.packet.kind == "command") 45000L else 600000L) }.keys.toList().forEach { decide(it, false) }
        var budget = 6
        for ((id, item) in outbox.toMap()) {
            if (now - item.start >= 120000) {
                outbox.remove(id)
                assigned.remove(id)
                show(MeshItem("expired:$id", "#${id.takeLast(6)}", "⌛ ACK", "status"))
                fail("offline")
            } else if (state.connected && now - item.last >= 5000 && budget-- > 0) {
                item.last = now
                emit(item.frame, "")
            }
        }
    }

    fun receive(frame: String, via: String) {
        val now = clock()
        val received = wire.decode(frame, now) ?: return
        val route = received.routeId
        // A neighbour may carry one extra hop. Never flood back into the same LAN or relay.
        if (received.forward != null && routed.size < 512 && (routed[route] ?: 0L) < now - 4000) {
            routed[route] = now
            emit(received.forward, via)
        }
        val p = received.packet ?: return
        val peer = p.from
        val old = members[peer.id]
        if (p.kind == "hello") {
            val epoch = p.text.substringBefore(':').toLongOrNull() ?: return
            if (epoch !in 0..1_000_000_000L || (old == null && members.size >= 11)) return
            if (old != null && (old.time > p.sent || old.term > epoch)) return
            val label = p.text.substringAfter(':', "")
            if (label.length > 160 || label.any { it.isISOControl() || it.category == CharCategory.FORMAT }) return
            members[peer.id] = Member(peer, epoch, label, p.sent)
            elect()
            if (old == null) hello()
            return
        }
        if (p.kind == "ack") {
            if (outbox[p.reply]?.peer == peer.id) outbox.remove(p.reply)
            return
        }
        if (p.kind == "task" && role != MeshRole.Group) return
        if (p.kind == "command" && (role != MeshRole.Device || peer.id != hub || old == null)) return
        if (p.kind !in setOf("command", "task", "message", "context", "status", "progress", "result")) return
        if (p.kind != "progress") {
            if (route !in seen && (seen.size >= 2048 || ((p.kind == "task" || p.kind == "command") && pending.size >= 16))) return
            if (p.kind == "task" && old == null && route !in seen) return
            transmit(peer, "ack", "", p.id, false)
            if (seen.putIfAbsent(route, p.sent + 151000) != null) return
        }
        val ref = p.reply.ifEmpty { p.id }
        val label = "${peer.name} · ${peer.id.takeLast(8)} · #${ref.takeLast(6)}"
        when (p.kind) {
            "command" -> {
                val command = DeviceCommand.parse(p.text.substringBefore('\n')) ?: return
                val value = p.text.substringAfter('\n', "")
                if (!command.valid(value) || p.reply.isNotEmpty() || p.sent > now + 5000 ||
                    now - p.sent >= 12000 || (command.media && !state.allowMedia)) {
                    return transmit(peer, "result", "denied", p.id)
                }
                when (command) {
                    DeviceCommand.Open -> {
                        pending[route] = Request(p, value)
                        show(MeshItem(route, label, value, "open_app", true))
                    }
                    DeviceCommand.Message -> {
                        show(MeshItem(route, label, value, "message"))
                        transmit(peer, "result", "delivered", p.id)
                    }
                    else -> runCommand(p, command, value)
                }
            }
            "task" -> {
                if (state.coordinator != peer.id) {
                    transmit(peer, "result", "⚠ coordinator", p.id)
                    return
                }
                val note = context[peer.id]
                val question = if (note == null) p.text else p.text.take(2100) + "\n\n[Context]\n" + note.take(1800)
                pending[route] = Request(p, question)
                show(MeshItem(route, label, question, "task", true))
            }
            "progress", "result" -> {
                val job = assigned[ref] ?: return
                if (job.peer != peer.id || (p.kind == "progress" && p.text.length <= job.length)) return
                if (job.result != null) {
                    if (p.kind != "result" || now >= job.deadline) return
                    outbox.remove(ref)
                    job.result.complete(p.text.take(512))
                }
                job.length = p.text.length
                if (p.kind == "result") assigned.remove(ref)
                show(MeshItem("answer:$ref", label, p.text, p.kind))
            }
            "status" -> transmit(peer, "result", "Zephyr • online • $model", p.id)
            else -> {
                if (p.kind == "context" && old != null) context[peer.id] = p.text
                show(MeshItem(route, label, p.text, p.kind))
            }
        }
    }

    // A coordinator uses one ticket per target. Register it before emitting even on a loopback link.
    fun request(to: String, command: DeviceCommand, value: String): Map<String, CompletableDeferred<String>> {
        if (role != MeshRole.Hub || !state.connected || !command.valid(value)) return emptyMap()
        val targets = members.values.filter { it.peer.id in state.devices && (to == "*" || it.peer.id == to) }
        if (targets.isEmpty() || outbox.size + targets.size > 32 || assigned.size + targets.size > 64) return emptyMap()
        val now = clock()
        return targets.associate { member ->
            val id = MeshWire.newId()
            val peer = member.peer
            val result = CompletableDeferred<String>()
            val frame = wire.encode(peer, id, "command", command.wire + "\n" + value, "", now)
            assigned[id] = Assignment(peer.id, now, result = result,
                deadline = now + if (command == DeviceCommand.Open) 50000 else 12000)
            outbox[id] = Pending(peer.id, frame, now, now)
            emit(frame, "")
            show(MeshItem("out:$id", "→ ${peer.name} · #${id.takeLast(6)}", command.wire + " " + value, "command"))
            peer.id to result
        }
    }

    fun closeRequests() {
        assigned.values.forEach { it.result?.complete("disconnected") }
        assigned.clear()
        outbox.clear()
    }

    private fun runCommand(packet: Packet, command: DeviceCommand, value: String) {
        if (running >= 2) return transmit(packet.from, "result", "busy", packet.id)
        running++
        scope.launch {
            try {
                val response = withTimeoutOrNull(4000) {
                    if (command.media && !state.allowMedia) "denied" else execute(command, value)
                } ?: "timeout"
                transmit(packet.from, "result", response.take(512), packet.id)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                transmit(packet.from, "result", "failed", packet.id)
            } finally {
                running--
            }
        }
    }

    fun decide(id: String, allow: Boolean) {
        if (allow && running >= 2) return fail("full")
        val request = pending.remove(id) ?: return
        val p = request.packet
        update(state.copy(inbox = state.inbox.map { if (it.id == id) it.copy(pending = false) else it }))
        if (!allow) return transmit(p.from, "result", "✗", p.id)
        if (p.kind == "command") {
            if (p.from.id != hub || hub !in members || clock() - p.sent >= 45000) {
                return transmit(p.from, "result", "expired", p.id)
            }
            return runCommand(p, DeviceCommand.Open, request.question)
        }
        running++
        scope.launch {
            try {
                val text = StringBuilder()
                var sent = 0L
                val completed = withTimeoutOrNull(120000) {
                    answer(request.question).collect { part ->
                        if (text.length + part.length > 4000) {
                            text.setLength(minOf(text.length, 3999))
                            text.append(part.take(3999 - text.length)).append("…")
                        } else text.append(part)
                        if (text.isNotBlank() && clock() - sent >= 1000 && text.length <= 1200) {
                            transmit(p.from, "progress", text.toString(), p.id, false)
                            sent = clock()
                        }
                    }
                    true
                }
                check(completed == true && text.isNotBlank())
                transmit(p.from, "result", text.toString(), p.id)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                fail("model")
                transmit(p.from, "result", "⚠ API", p.id)
            } finally {
                running--
            }
        }
    }
}
