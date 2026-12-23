// 保护：同一指令经多条路由到达时，只接受扫码绑定的协调者，且只执行一次。
package com.niki914.zafiro.app.mesh

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.Decoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MeshDevicesTest {
    private class Network(scope: CoroutineScope) {
        var time = 1700000000000L
        val secret = MeshWire.newSecret()
        val calls = mutableListOf<Pair<Int, DeviceCommand>>()
        private val frames = ArrayDeque<Pair<Int, String>>()
        private val wires = List(3) { MeshWire(secret, "Phone $it") }
        val nodes = wires.mapIndexed { i, wire ->
            MeshNode(wire, scope, { frame, _ -> frames.add(i to frame) }, { error("Unexpected LLM") },
                {}, { time }, if (i == 0) MeshRole.Hub else MeshRole.Device, wires[0].self) { command, _ ->
                    calls.add(i to command)
                    "ok$i"
                }
        }
        init {
            nodes.forEach { it.link("lan", true) }
            pump()
        }
        fun pump() {
            var budget = 300
            while (frames.isNotEmpty()) {
                check(budget-- > 0)
                val (source, frame) = frames.removeFirst()
                nodes.forEachIndexed { index, node ->
                    if (kotlin.math.abs(source - index) == 1) {
                        node.receive(frame, "lan")
                        node.receive(frame, "ble")
                    }
                }
            }
        }
        fun inject(from: Int, to: Int, kind: String, text: String) {
            val hello = wires[to].encode(null, MeshWire.newId(), "hello", "0:", "", time)
            val peer = wires[from].decode(hello, time)!!.packet!!.from
            nodes[to].receive(wires[from].encode(peer, MeshWire.newId(), kind, text, "", time), "lan")
        }
    }

    @Test fun twoHopFanoutKeepsPermissionsAndDeduplicatesAcrossLinks() = runTest {
        val net = Network(this)
        val (hub, a, b) = net.nodes
        b.allowMedia(true)
        val results = hub.request("*", DeviceCommand.Next, "")
        net.pump()
        runCurrent()
        net.pump()
        assertEquals("denied", results.getValue(a.wire.self).await())
        assertEquals("ok2", results.getValue(b.wire.self).await())
        assertEquals(listOf(2 to DeviceCommand.Next), net.calls)
    }

    @Test fun anotherRoomMemberCannotClaimControlOrTriggerAModel() = runTest {
        val net = Network(this)
        net.nodes[2].allowMedia(true)
        net.inject(1, 2, "command", "pause\n")
        net.inject(0, 2, "task", "send to remote model")
        runCurrent()
        assertTrue(net.calls.isEmpty())
        assertTrue(net.nodes[2].state.inbox.none { it.pending })
    }

    @Test fun openWaitsForLocalConsentAndCannotRunTwice() = runTest {
        val net = Network(this)
        val (hub, a) = net.nodes
        hub.request(a.wire.self, DeviceCommand.Open, "org.example.app")
        net.pump()
        runCurrent()
        assertTrue(net.calls.isEmpty())
        val pending = a.state.inbox.single { it.pending }
        repeat(2) { a.decide(pending.id, true) }
        runCurrent()
        assertEquals(listOf(1 to DeviceCommand.Open), net.calls)
    }

    @Test fun staleApprovalAndLateCommandsCannotExecute() = runTest {
        val net = Network(this)
        val (hub, a) = net.nodes
        hub.request(a.wire.self, DeviceCommand.Open, "org.example.app")
        net.pump()
        val pending = a.state.inbox.single { it.pending }
        val status = hub.request(a.wire.self, DeviceCommand.Status, "").getValue(a.wire.self)
        net.time += 46000
        a.decide(pending.id, true)
        hub.tick()
        net.pump()
        runCurrent()
        assertEquals("timeout", status.await())
        assertTrue(net.calls.isEmpty())
    }

    @Test fun scannedInvitationRetainsCoordinatorAndRejectsExpiryOrUnsafeRelay() {
        val now = 1700000000000L
        val code = MeshInvite(MeshWire.newSecret(), "wss://server.example/mesh", true, true, MeshWire.newId(), now + 5000)
        val bits = QRCodeWriter().encode(code.encode(), BarcodeFormat.QR_CODE, 0, 0,
            mapOf(com.google.zxing.EncodeHintType.MARGIN to 0))
        val decoded = Decoder().decode(bits).text
        assertEquals(code.encode(), MeshInvite.parse(decoded, now)?.encode())
        assertNull(MeshInvite.parse(decoded, now + 5000))
        val bad = MeshInvite(code.secret, "ws://server.example/mesh", true, false, code.hub, code.expires)
        assertNull(MeshInvite.parse(bad.encode(), now))
    }
}
