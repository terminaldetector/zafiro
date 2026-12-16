// 保护：旧版 Android 不得将副屏手势送到主屏，并发手势不得互相取消。
package com.niki914.zafiro.accessibility.driver

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GestureDispatcherTest {
    @Test
    fun androidTenOnlyDispatchesToThePhone() = runTest {
        val dispatcher = GestureDispatcher(api = 29)
        val sent = mutableListOf<Int>()
        val results = listOf(39, 0).map { id ->
            dispatcher.dispatch(id) { sent.add(id) }
        }
        assertEquals(listOf(false, true), results)
        assertEquals(listOf(0), sent)
    }

    @Test
    fun androidElevenAcceptsSecondaryButRejectsInvalidDisplays() = runTest {
        val dispatcher = GestureDispatcher(api = 30)
        val sent = mutableListOf<Int>()
        val results = listOf(-1, 39).map { id ->
            dispatcher.dispatch(id) { sent.add(id) }
        }
        assertEquals(listOf(false, true), results)
        assertEquals(listOf(39), sent)
    }

    @Test
    fun overlappingGesturesWaitForCompletion() = runTest {
        val dispatcher = GestureDispatcher(api = 34)
        val order = mutableListOf<String>()
        val first = async {
            dispatcher.dispatch(0) {
                order.add("begin")
                delay(100)
                order.add("end")
            }
        }
        val second = async { dispatcher.dispatch(0) { order.add("next") } }
        first.await()
        second.await()
        assertEquals(listOf("begin", "end", "next"), order)
    }

    @Test
    fun deniedGestureFailsAndReleasesTheNextRequest() = runTest {
        val dispatcher = GestureDispatcher(api = 34)
        assertFalse(dispatcher.dispatch(0) { throw SecurityException() })
        assertTrue(dispatcher.dispatch(0) { true })
    }
}
