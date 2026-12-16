package com.niki914.zafiro.app.mesh

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class MeshNodeTest {
    private class Triangle(scope: CoroutineScope) {
        var time = 1700000000000L
        var lost = false
        val questions = mutableListOf<String>()
        val frames = ArrayDeque<Pair<Int, String>>()
        val secret = MeshWire.newSecret()
        val nodes = (0..2).map { index ->
            MeshNode(MeshWire(secret, "Phone $index"), scope,
                { frame, _ -> frames.add(index to frame) },
                { text -> questions.add(text); flowOf("From ", "phone $index") }, {}, { time })
        }
        init {
            nodes.forEachIndexed { i, node -> node.link("ble", true); node.advertise("model$i") }
            pump()
            nodes.first().claim()
            pump()
        }
        fun pump() {
            var count = 0
            while (frames.isNotEmpty()) {
                check(count++ < 200)
                val (from, frame) = frames.removeFirst()
                if (!lost) nodes.forEachIndexed { i, node ->
                    if (kotlin.math.abs(from - i) == 1) {
                        node.receive(frame, "ble")
                        node.receive(frame, "ble")
                    }
                }
            }
        }
    }

    @Test fun threePhonesViaMiddleWithDuplicatesAndCoordinatorChange() = runBlocking {
        val network = Triangle(this)
        val (a, b, c) = network.nodes
        assertTrue(network.nodes.all { it.state.peers.size == 2 && it.state.coordinator == a.wire.self })
        assertEquals("model2", a.state.models[c.wire.self])
        a.send(c.wire.self, "context", "Private note")
        network.pump()
        assertTrue(b.state.inbox.isEmpty())
        a.send("*", "task", "Summarize", "medium")
        network.pump()
        val rb = b.state.inbox.single { it.pending }
        val rc = c.state.inbox.single { it.pending }
        assertTrue(rb.text.contains("medium") && !rb.text.contains("Private note"))
        assertTrue(rc.text.contains("Private note"))
        assertTrue(network.questions.isEmpty())
        c.claim()
        network.pump()
        assertTrue(network.nodes.all { it.state.coordinator == c.wire.self })
        b.decide(rb.id, true)
        c.decide(rc.id, true)
        c.decide(rc.id, true)
        yield()
        network.pump()
        assertEquals(2, network.questions.size)
        assertEquals(setOf("From phone 1", "From phone 2"), a.state.inbox.filter { it.kind == "result" }.map { it.text }.toSet())
        assertTrue(a.state.inbox.none { it.kind == "progress" })
        a.send("*", "task", "old coordinator")
        assertEquals("invalid", a.state.error)
    }

    @Test fun retryAfterOutageRefusalAndExpiry() = runBlocking {
        val network = Triangle(this)
        val (a, _, c) = network.nodes
        network.lost = true
        a.send(c.wire.self, "task", "Once")
        network.pump()
        network.lost = false
        network.time += 6000
        a.tick()
        network.pump()
        val item = c.state.inbox.single { it.pending }
        c.decide(item.id, false)
        network.pump()
        assertEquals("✗", a.state.inbox.first().text)
        assertTrue(network.questions.isEmpty())
        network.time += 61000
        c.tick()
        assertEquals(c.wire.self, c.state.coordinator)
        assertTrue(c.state.peers.isEmpty())
    }

    @Test fun confidentialityExpiryAndTampering() {
        val code = MeshWire.newSecret()
        val a = MeshWire(code, "A")
        val b = MeshWire(code, "B")
        val c = MeshWire(code, "C")
        val hello = b.encode(null, MeshWire.newId(), "hello", "0:x", "", 1000000)
        val recipient = a.decode(hello, 1000000)!!.packet!!.from
        val frame = a.encode(recipient, MeshWire.newId(), "message", "Sensitive", "", 1000000)
        assertNull(c.decode(frame, 1000000)!!.packet)
        val next = c.decode(frame, 1000000)!!.forward!!
        assertNull(c.decode(next, 1000000))
        assertEquals("Sensitive", b.decode(next, 1000000)!!.packet!!.text)
        assertNull(b.decode(frame, 1150001))
        assertNull(b.decode(frame, 969999))
        assertNull(b.decode(frame.replaceRange(15, 17, if (frame.substring(15,17) == "AA") "BB" else "AA"), 1000000))
        assertNull(MeshWire(MeshWire.newSecret(), "D").decode(hello, 1000000))
        assertNull(b.decode("not-a-packet", 1000000))
        assertTrue(validRelay("wss://relay.example:8443/mesh"))
        listOf("ws://relay/mesh", "wss://user@relay/mesh", "wss://relay/mesh?", "wss://relay/path").forEach {
            assertFalse(validRelay(it))
        }
    }
}
