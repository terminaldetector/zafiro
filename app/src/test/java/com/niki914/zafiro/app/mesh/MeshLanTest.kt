// 保护：短包之后的整帧不能被截断，超长包、明文分隔符和非法字节不能混入密文通道。
package com.niki914.zafiro.app.mesh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface

class MeshLanTest {
    private val local = InetAddress.getByName("127.0.0.1")

    @Test fun multicastUsesASeparateUnicastSourceAddress() {
        val nic = NetworkInterface.getByInetAddress(local)
        MulticastSocket(null).use { receiver ->
            val address = InetAddress.getByName("239.255.90.80")
            receiver.bind(InetSocketAddress(address, 0))
            receiver.soTimeout = 2_000
            val group = InetSocketAddress(address, receiver.localPort)
            receiver.joinGroup(group, nic)
            MulticastSocket(InetSocketAddress(local, 0)).use { sender ->
                sender.networkInterface = nic
                sender.timeToLive = 1
                val lan = LanDatagrams(receiver, sender, group)
                val message = "aB9-".repeat(12_288)
                lan.send(message)
                assertEquals(message, lan.receive())
            }
        }
    }

    @Test fun shortThenFullSizeFrameIsNotTruncated() {
        DatagramSocket(0, local).use { socket ->
            socket.soTimeout = 2_000
            val lan = LanDatagrams(socket, socket, InetSocketAddress(local, socket.localPort))
            listOf("a", "aB9-_" + "X".repeat(49_152 - 5)).forEach { message ->
                lan.send(message)
                assertEquals(message, lan.receive())
            }
        }
    }

    @Test fun oversizedAndInvalidDatagramsAreDroppedBeforeDelivery() {
        DatagramSocket(0, local).use { socket ->
            socket.soTimeout = 2_000
            val destination = InetSocketAddress(local, socket.localPort)
            val lan = LanDatagrams(socket, socket, destination)
            listOf("A".repeat(49_160), "", "AB==", "AB\n", "Я").forEach { message ->
                val data = message.toByteArray()
                socket.send(DatagramPacket(data, data.size, destination))
                assertNull(lan.receive())
            }
        }
    }

    @Test fun malformedOutgoingFramesNeverReachTheSocket() {
        DatagramSocket(0, local).use { socket ->
            socket.soTimeout = 2_000
            val lan = LanDatagrams(socket, socket, InetSocketAddress(local, socket.localPort))
            listOf("A".repeat(49_153), "A=B", "+/", "hello world", "VALID").forEach(lan::send)
            assertEquals("VALID", lan.receive())
        }
    }
}
