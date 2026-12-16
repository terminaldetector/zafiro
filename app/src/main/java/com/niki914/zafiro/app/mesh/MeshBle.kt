package com.niki914.zafiro.app.mesh

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelUuid
import android.os.SystemClock
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** One explicit session. Each side advertises the same service and writes to its peer.
 * All GATT state, including callbacks, belongs to the worker thread. No peer addresses persist.
 */
@SuppressLint("MissingPermission")
internal class MeshBle(
    context: Context,
    private val frame: (String) -> Unit,
    private val ready: (Boolean) -> Unit,
) {
    private val app = context.applicationContext
    private val worker = HandlerThread("ZephyrBle").apply { start() }
    private val handler = Handler(worker.looper)
    private val closed = AtomicBoolean()
    private val starting = AtomicBoolean()
    private val queued = AtomicInteger()
    private val manager = app.getSystemService(BluetoothManager::class.java)
    private var advertiser: BluetoothLeAdvertiser? = null
    private var scanner: BluetoothLeScanner? = null
    private var server: BluetoothGattServer? = null
    private val links = mutableMapOf<BluetoothDevice, Link>()
    private val receivers = mutableMapOf<BluetoothDevice, BleChunks.Receiver>()
    private val retryAfter = mutableMapOf<BluetoothDevice, Long>()
    private var advertising = false
    private var started = 0L

    private fun available() = Build.VERSION.SDK_INT >= 31 &&
        app.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
        app.checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE) == PackageManager.PERMISSION_GRANTED &&
        app.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED &&
        manager?.adapter?.isEnabled == true

    private fun dispatch(action: () -> Unit) {
        if (closed.get()) return
        handler.post {
            if (!closed.get()) {
                try {
                    action()
                } catch (_: RuntimeException) {
                    fail()
                }
            }
        }
    }

    fun start() {
        if (!starting.compareAndSet(false, true)) return
        dispatch {
            if (!available()) return@dispatch fail()
            val adapter = manager?.adapter ?: return@dispatch fail()
            advertiser = adapter.bluetoothLeAdvertiser ?: return@dispatch fail()
            scanner = adapter.bluetoothLeScanner ?: return@dispatch fail()
            val service = BluetoothGattService(SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
            service.addCharacteristic(BluetoothGattCharacteristic(
                DATA, BluetoothGattCharacteristic.PROPERTY_WRITE, BluetoothGattCharacteristic.PERMISSION_WRITE,
            ))
            started = now()
            server = manager.openGattServer(app, inbound) ?: return@dispatch fail()
            if (server?.addService(service) != true) return@dispatch fail()
            maintain()
        }
    }

    private fun maintain() {
        val time = now()
        if (!available() || (!advertising && time - started > 15_000L)) return fail()
        receivers.values.forEach { it.expire(time) }
        retryAfter.entries.removeAll { it.value <= time }
        links.values.toList().forEach { link ->
            if (link.deadline <= time) link.drop()
        }
        handler.postDelayed({ dispatch { maintain() } }, 3000)
    }

    fun send(text: String) {
        if (closed.get() || !BleChunks.valid(text)) return
        if (queued.incrementAndGet() > QUEUE_LIMIT) {
            queued.decrementAndGet()
            return
        }
        dispatch {
            queued.decrementAndGet()
            links.values.toList().forEach { it.offer(text) }
        }
    }

    private val inbound = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService) = dispatch {
            if (status != BluetoothGatt.GATT_SUCCESS || service.uuid != SERVICE) return@dispatch fail()
            val data = AdvertiseData.Builder().addServiceUuid(ParcelUuid(SERVICE))
                .setIncludeDeviceName(false).setIncludeTxPowerLevel(false).build()
            val settings = AdvertiseSettings.Builder().setConnectable(true)
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED).build()
            advertiser?.startAdvertising(settings, data, announce)
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) = dispatch {
            if (newState == BluetoothProfile.STATE_DISCONNECTED) receivers.remove(device)
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice, requestId: Int, characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray,
        ) = dispatch {
            var payload: String? = null
            val valid = responseNeeded && !preparedWrite && offset == 0 && characteristic.uuid == DATA &&
                (device in receivers || receivers.size < MAX_PEERS) &&
                receivers.getOrPut(device) { BleChunks.Receiver() }.accept(value, now()) { payload = it }
            if (responseNeeded) {
                val status = if (valid) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_FAILURE
                server?.sendResponse(device, requestId, status, 0, null)
            }
            if (!valid) {
                receivers.remove(device)
                server?.cancelConnection(device)
            } else payload?.let(frame)
        }
    }

    private val announce = object : AdvertiseCallback() {
        override fun onStartFailure(errorCode: Int) = dispatch { fail() }
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings) = dispatch {
            val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE)).build()
            val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_BALANCED).build()
            scanner?.startScan(listOf(filter), settings, scan)
            advertising = true
            ready(true)
        }
    }

    private val scan = object : ScanCallback() {
        override fun onScanFailed(errorCode: Int) = dispatch { fail() }
        override fun onScanResult(callbackType: Int, result: ScanResult) = dispatch {
            val device = result.device
            if (!result.isConnectable || links.size >= MAX_PEERS || device in links || device in retryAfter) {
                return@dispatch
            }
            val link = Link(device)
            links[device] = link
            link.connect()
        }
    }

    private inner class Link(private val device: BluetoothDevice) : BluetoothGattCallback() {
        private var client: BluetoothGatt? = null
        private var target: BluetoothGattCharacteristic? = null
        private var mtu = 23
        private var discovering = false
        private var serial = 0
        private var sending: BleChunks.Sender? = null
        private val pending = ArrayDeque<Pair<Long, String>>()
        var deadline = now() + CONNECT_MS
            private set

        @Suppress("DEPRECATION")
        fun connect() {
            client = device.connectGatt(app, false, this, BluetoothDevice.TRANSPORT_LE)
            if (client == null) drop()
        }

        fun offer(text: String) {
            if (pending.size == QUEUE_LIMIT) pending.removeFirst()
            pending.addLast(now() + 30_000L to text)
            if (sending == null) writeNext()
        }

        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) = dispatch {
            if (client !== gatt) return@dispatch
            if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                return@dispatch drop()
            }
            if (newState == BluetoothProfile.STATE_CONNECTED && !discovering) {
                gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                if (gatt.requestMtu(517)) {
                    // Android 14 may ignore a second MTU request on a shared ACL connection.
                    // Keep the safe 23-byte default if no completion arrives.
                    handler.postDelayed({
                        dispatch { if (client === gatt) discover(gatt) }
                    }, 1500L)
                } else discover(gatt)
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) = dispatch {
            if (client !== gatt) return@dispatch
            if (status == BluetoothGatt.GATT_SUCCESS) this@Link.mtu = mtu.coerceIn(23, 517)
            discover(gatt)
        }

        private fun discover(gatt: BluetoothGatt) {
            if (discovering) return
            discovering = true
            if (!gatt.discoverServices()) drop()
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) = dispatch {
            if (client !== gatt || target != null) return@dispatch
            if (status != BluetoothGatt.GATT_SUCCESS) return@dispatch drop()
            target = gatt.getService(SERVICE)?.getCharacteristic(DATA) ?: return@dispatch drop()
            writeNext()
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int,
        ) = dispatch {
            if (client !== gatt || characteristic.uuid != DATA) return@dispatch
            if (status == BluetoothGatt.GATT_SUCCESS) writeNext() else drop()
        }

        @Suppress("DEPRECATION")
        private fun writeNext() {
            val gatt = client ?: return
            val out = target ?: return
            // Advance only on acknowledgement. A slow peer never stalls the other links.
            while (true) {
                val packet = sending?.next(mtu)
                if (packet != null) {
                    deadline = now() + 12_000L
                    val type = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                    val sent = if (Build.VERSION.SDK_INT >= 33) {
                        gatt.writeCharacteristic(out, packet, type) == BluetoothStatusCodes.SUCCESS
                    } else {
                        out.writeType = type
                        out.value = packet
                        gatt.writeCharacteristic(out)
                    }
                    if (!sent) drop()
                    return
                }
                sending = null
                deadline = Long.MAX_VALUE
                val (expiry, text) = pending.removeFirstOrNull() ?: return
                if (now() < expiry) sending = BleChunks.Sender(++serial, text)
            }
        }

        fun drop() {
            links.remove(device)
            if (retryAfter.size < MAX_PEERS * 4) retryAfter[device] = now() + 5000
            pending.clear()
            sending = null
            target = null
            val old = client
            client = null
            runCatching { old?.disconnect() }
            runCatching { old?.close() }
        }
    }

    private fun fail() {
        if (!closed.get()) {
            close()
            ready(false)
        }
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        handler.postAtFrontOfQueue {
            handler.removeCallbacksAndMessages(null)
            runCatching { scanner?.stopScan(scan) }
            runCatching { advertiser?.stopAdvertising(announce) }
            links.values.toList().forEach { it.drop() }
            receivers.keys.forEach { runCatching { server?.cancelConnection(it) } }
            receivers.clear()
            retryAfter.clear()
            runCatching { server?.close() }
            server = null
            scanner = null
            advertiser = null
            worker.quitSafely()
        }
    }

    private companion object {
        val SERVICE: UUID = UUID.fromString("2bc5242a-9720-49c5-b613-962ccb5a81af")
        val DATA: UUID = UUID.fromString("8973db83-35fa-49f9-a38b-3856f42c9197")
        const val MAX_PEERS = 4
        const val QUEUE_LIMIT = 8
        const val CONNECT_MS = 20_000L
        fun now() = SystemClock.elapsedRealtime()
    }
}
