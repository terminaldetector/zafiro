package com.niki914.zafiro.app.mesh

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketException

private const val GROUP = "239.255.90.80"
private const val PORT = 45878
private const val LIMIT = 48 * 1024

/** A single start/close lifecycle. The caller owns encryption, retries and duplicate suppression. */
internal class MeshLan(
    context: Context,
    private val frame: (String) -> Unit,
    private val ready: (Boolean) -> Unit,
) {
    private val app = context.applicationContext
    @Volatile private var outgoing: Channel<String>? = null
    private val job = CoroutineScope(Dispatchers.IO).launch(start = CoroutineStart.LAZY) {
        try {
            observeWifi()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            ready(false)
        }
    }

    fun start() {
        job.start()
    }

    fun send(text: String) {
        if (text.length in 1..LIMIT) outgoing?.trySend(text)
    }

    fun close() {
        job.cancel()
    }

    private suspend fun observeWifi() {
        val connectivity = checkNotNull(app.getSystemService(ConnectivityManager::class.java))
        val wifi = checkNotNull(app.getSystemService(WifiManager::class.java))
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        val callback = WifiCallback()
        connectivity.registerNetworkCallback(request, callback)
        try {
            callback.current.collectLatest { link ->
                if (link == null) {
                    ready(false)
                    return@collectLatest
                }
                while (currentCoroutineContext().isActive) {
                    try {
                        connect(wifi, link)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Wi-Fi can become available before the interface is ready for multicast.
                    } finally {
                        outgoing = null
                        ready(false)
                    }
                    delay(3_000)
                }
            }
        } finally {
            connectivity.unregisterNetworkCallback(callback)
        }
    }

    private suspend fun connect(wifi: WifiManager, link: WifiLink) {
        val nic = checkNotNull(NetworkInterface.getByName(link.name))
        check(nic.isUp && !nic.isLoopback)
        val source = nic.inetAddresses.toList().first { it in link.addresses }
        val group = InetSocketAddress(InetAddress.getByName(GROUP), PORT)
        val lock = wifi.createMulticastLock("Zephyr:MeshLan")
        lock.acquire()
        try {
            MulticastSocket(null).use { reader ->
                reader.reuseAddress = true
                link.network.bindSocket(reader)
                reader.bind(group)
                reader.networkInterface = nic
                reader.joinGroup(group, nic)
                // A group-bound socket rejects outbound datagrams on Linux. Pin the sender to Wi-Fi.
                MulticastSocket(null).use { writer ->
                    link.network.bindSocket(writer)
                    writer.bind(InetSocketAddress(source, 0))
                    writer.networkInterface = nic
                    writer.timeToLive = 1
                    transfer(reader, writer, group)
                }
            }
        } finally {
            lock.release()
        }
    }

    private suspend fun transfer(
        reader: MulticastSocket,
        writer: MulticastSocket,
        group: InetSocketAddress,
    ) = coroutineScope {
        val packets = LanDatagrams(reader, writer, group)
        val queue = Channel<String>(24)
        try {
            outgoing = queue
            ready(true)
            launch(Dispatchers.IO) {
                while (isActive) {
                    val message = try {
                        packets.receive()
                    } catch (error: SocketException) {
                        ensureActive()
                        throw error
                    } ?: continue
                    ensureActive()
                    frame(message)
                }
            }
            for (message in queue) {
                ensureActive()
                packets.send(message)
            }
        } finally {
            // close() releases multicast membership and unblocks receive before waiting for the reader.
            outgoing = null
            queue.cancel()
            reader.close()
        }
    }
}

private data class WifiLink(val network: Network, val name: String, val addresses: List<Inet4Address>)

// Android serializes these callbacks. Never use the process default network as a fallback.
private class WifiCallback : ConnectivityManager.NetworkCallback() {
    val current = MutableStateFlow<WifiLink?>(null)
    private val links = linkedMapOf<Network, WifiLink>()
    private val allowed = mutableSetOf<Network>()
    private val blocked = mutableSetOf<Network>()

    override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            !caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
            !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        ) allowed.add(network) else allowed.remove(network)
        update()
    }

    override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
        val name = properties.interfaceName
        val addresses = properties.linkAddresses.map { it.address }.filterIsInstance<Inet4Address>()
        if (name.isNullOrBlank() || addresses.isEmpty()) links.remove(network)
        else links[network] = WifiLink(network, name, addresses)
        update()
    }

    override fun onBlockedStatusChanged(network: Network, isBlocked: Boolean) {
        if (isBlocked) blocked.add(network) else blocked.remove(network)
        update()
    }

    override fun onLost(network: Network) {
        allowed.remove(network)
        blocked.remove(network)
        links.remove(network)
        update()
    }

    private fun update() {
        current.value = links.values.lastOrNull { it.network in allowed && it.network !in blocked }
    }
}

internal class LanDatagrams(
    private val reader: DatagramSocket,
    private val writer: DatagramSocket,
    private val group: InetSocketAddress,
) {
    // One spare byte makes an oversized, truncated datagram distinguishable from a full-size frame.
    private val packet = DatagramPacket(ByteArray(LIMIT + 1), LIMIT + 1)

    fun receive(): String? {
        packet.length = packet.data.size
        reader.receive(packet)
        if (packet.length !in 1..LIMIT) return null
        return String(packet.data, packet.offset, packet.length, Charsets.US_ASCII).takeIf { it.isFrame() }
    }

    fun send(text: String) {
        if (!text.isFrame()) return
        val data = text.toByteArray(Charsets.US_ASCII)
        writer.send(DatagramPacket(data, data.size, group))
    }

    private fun String.isFrame() = length in 1..LIMIT && all {
        it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_'
    }
}
