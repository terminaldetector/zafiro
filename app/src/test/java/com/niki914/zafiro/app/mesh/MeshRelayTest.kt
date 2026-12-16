package com.niki914.zafiro.app.mesh

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.Proxy
import java.util.concurrent.TimeUnit

class MeshRelayTest {
    // Optional end-to-end test. A loopback interceptor exists only here, never in the APK.
    @Test fun liveThreeWayRelay() {
        val python = System.getenv("ZEPHYR_MESH_PYTHON")
        assumeTrue(!python.isNullOrBlank())
        val secret = MeshWire.newSecret()
        val room = MeshWire.roomId(secret)
        val root = listOf(File("mesh-relay"), File("../mesh-relay")).first { it.isDirectory }
        val process = ProcessBuilder(python, "-B", "-u", "-c", """
            import asyncio, relay
            async def main():
                async with relay.serve("$room", port=0) as server:
                    print(server.sockets[0].getsockname()[1])
                    await asyncio.sleep(30)
            asyncio.run(main())
        """.trimIndent()).directory(root).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        try {
            val port = checkNotNull(process.inputStream.bufferedReader().readLine()).toInt()
            val http = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).addInterceptor { chain ->
                val request = chain.request()
                chain.proceed(request.newBuilder().url("http://127.0.0.1:$port/mesh").build())
            }.build()
            runBlocking {
                val session = CoroutineScope(coroutineContext + SupervisorJob())
                val clients = mutableListOf<MeshRelay>()
                try {
                    val nodes = (0..2).map { i ->
                        val wire = MeshWire(secret, "phone$i")
                        val node = MeshNode(wire, session, { frame, via -> if (via.isEmpty()) clients[i].send(frame) },
                            { flowOf("reply", " from $i") }, {})
                        clients.add(MeshRelay(session, "wss://localhost/mesh", room,
                            { node.receive(it, "relay") }, { node.link("relay", it) }, http))
                        node
                    }
                    withTimeout(12000) {
                        clients.forEach { it.start() }
                        while (nodes.any { it.state.peers.size != 2 }) delay(10)
                        nodes[0].claim()
                        while (nodes.any { it.state.coordinator != nodes[0].wire.self }) delay(10)
                        nodes[0].send("*", "task", "test")
                        for (node in nodes.drop(1)) {
                            while (node.state.inbox.none { it.pending }) delay(10)
                            node.decide(node.state.inbox.single { it.pending }.id, true)
                        }
                        while (nodes[0].state.inbox.count { it.kind == "result" } < 2) delay(10)
                        assertEquals(setOf("reply from 1", "reply from 2"),
                            nodes[0].state.inbox.filter { it.kind == "result" }.map { it.text }.toSet())
                    }
                } finally {
                    clients.forEach { it.close() }
                    session.cancel()
                }
            }
        } finally {
            process.destroy()
            if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly()
        }
    }
}
