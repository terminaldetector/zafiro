package com.niki914.zafiro.app.mesh

import java.nio.ByteBuffer

/** Ordered GATT writes, one incomplete frame per peer. Header fields are unsigned, big endian. */
internal object BleChunks {
    private const val HEADER = 6
    private const val MAX_SIZE = 49_152
    private const val IDLE_MS = 15_000L
    private const val LIFETIME_MS = 300_000L

    private fun allowed(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '-' || c == '_'

    fun valid(text: String) = text.length in 1..MAX_SIZE && text.all(::allowed)

    class Sender(private val id: Int, private val text: String) {
        private var offset = 0

        fun next(mtu: Int): ByteArray? {
            if (offset == text.length) return null
            // ATT write header is three octets. The GATT attribute itself may not exceed 512.
            val count = minOf(mtu.coerceIn(23, 515) - 3 - HEADER, text.length - offset)
            val packet = ByteBuffer.allocate(HEADER + count)
                .putShort(id.toShort()).putShort(text.length.toShort()).putShort(offset.toShort())
            repeat(count) { packet.put(text[offset++].code.toByte()) }
            return packet.array()
        }
    }

    class Receiver {
        private var body = StringBuilder()
        private var id = -1
        private var expected = 0
        private var start = 0L
        private var last = 0L

        fun expire(now: Long) {
            if (id != -1 && (now - last >= IDLE_MS || now - start >= LIFETIME_MS)) reset()
        }

        private fun reset() {
            body = StringBuilder()
            id = -1
        }

        fun accept(value: ByteArray, now: Long, deliver: (String) -> Unit): Boolean {
            expire(now)
            if (value.size !in HEADER + 1..512) return false
            val packet = ByteBuffer.wrap(value)
            val serial = packet.short.toInt() and 0xffff
            val size = packet.short.toInt() and 0xffff
            val offset = packet.short.toInt() and 0xffff
            if (size !in 1..MAX_SIZE || offset + packet.remaining() > size) return false
            for (i in HEADER until value.size) if (!allowed(value[i].toInt().toChar())) return false
            if (offset == 0) {
                reset()
                start = now
                id = serial
                expected = size
            }
            if (serial != id || size != expected || offset != body.length) return false
            while (packet.hasRemaining()) body.append(packet.get().toInt().toChar())
            last = now
            if (body.length == size) {
                val text = body.toString()
                reset()
                deliver(text)
            }
            return true
        }
    }
}
