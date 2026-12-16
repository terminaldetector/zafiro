package com.niki914.zafiro.app.mesh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// 保护：MTU 变化、包乱序与过期不得造成串包、截断或把残缺密文交给上层。
class BleChunksTest {
    @Test
    fun largestFrameSurvivesUnsignedOffsetsAndMtuChanges() {
        val text = "Az09_-".repeat(8192)
        val tx = BleChunks.Sender(0xffff, text)
        val rx = BleChunks.Receiver()
        val received = mutableListOf<String>()
        var n = 0L
        while (true) {
            val mtu = when (n % 3) { 0L -> 23; 1L -> 247; else -> 517 }
            val chunk = tx.next(mtu) ?: break
            assertTrue(chunk.size <= minOf(512, mtu - 3))
            assertTrue(rx.accept(chunk, n++) { received.add(it) })
        }
        assertEquals(listOf(text), received)
    }

    @Test
    fun laterFragmentsCannotSkipMissingWrites() {
        val tx = BleChunks.Sender(2, "x".repeat(30))
        val rx = BleChunks.Receiver()
        val fail: (String) -> Unit = { error("Incomplete frame delivered") }
        assertTrue(rx.accept(tx.next(23)!!, 0, fail))
        tx.next(23)
        assertFalse(rx.accept(tx.next(23)!!, 1, fail))
    }

    @Test
    fun interruptedFrameCannotFinishItsReplacement() {
        val previous = BleChunks.Sender(1, "a".repeat(15))
        val next = BleChunks.Sender(2, "b".repeat(15))
        val received = mutableListOf<String>()
        val rx = BleChunks.Receiver()
        rx.accept(previous.next(23)!!, 0) { received.add(it) }
        rx.accept(next.next(23)!!, 1) { received.add(it) }
        assertFalse(rx.accept(previous.next(23)!!, 2) { received.add(it) })
        rx.accept(next.next(23)!!, 3) { received.add(it) }
        assertEquals(listOf("b".repeat(15)), received)
    }

    @Test
    fun expiredPrefixCannotReviveAfterReconnect() {
        val tx = BleChunks.Sender(9, "q".repeat(15))
        val rx = BleChunks.Receiver()
        rx.accept(tx.next(23)!!, 0) { error("Unexpected frame") }
        assertFalse(rx.accept(tx.next(23)!!, 20_000) { error("Expired frame") })
    }

    @Test
    fun rejectsOversizeAndNonWireInputBeforeDelivery() {
        val rx = BleChunks.Receiver()
        val fail: (String) -> Unit = { error("Invalid frame delivered") }
        assertFalse(rx.accept(BleChunks.Sender(5, "a".repeat(49153)).next(23)!!, 0, fail))
        assertFalse(rx.accept(BleChunks.Sender(6, "abc!").next(23)!!, 1, fail))
        assertFalse(rx.accept(byteArrayOf(0, 1, 2), 2, fail))
    }
}
