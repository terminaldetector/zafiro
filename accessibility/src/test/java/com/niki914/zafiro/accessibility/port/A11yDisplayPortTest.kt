// 保护：手势失败不重试到主屏，副屏返回键不影响用户当前应用。
package com.niki914.zafiro.accessibility.port

import android.accessibilityservice.AccessibilityService
import android.view.KeyEvent
import com.niki914.zafiro.accessibility.driver.AccessibilityDriver
import com.niki914.zafiro.api.screen.ActionStatus
import com.niki914.zafiro.api.screen.PointerAction
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito

class A11yDisplayPortTest {
    private val driver = Mockito.mock(AccessibilityDriver::class.java)

    @Test
    fun rejectedSwipeOnlyAttemptsTheRequestedDisplayOnce() = runTest {
        val displays = mutableListOf<Int>()
        val recorder = object : AccessibilityDriver by driver {
            override suspend fun dispatchGesture(
                displayId: Int,
                startX: Float,
                startY: Float,
                endX: Float,
                endY: Float,
                duration: Long,
            ): Boolean {
                displays.add(displayId)
                return false
            }
        }
        val port = A11yDisplayPort(39, recorder)

        val status = port.inject(PointerAction.Swipe(1, 2, 20, 40, 300))

        assertEquals(ActionStatus.Failed("ACTION_FAILED"), status)
        assertEquals(listOf(39), displays)
        Mockito.verifyNoInteractions(driver)
    }

    @Test
    fun secondaryDisplayCannotSendGlobalBackOrHome() = runTest {
        val port = A11yDisplayPort(39, driver)
        val rejected = ActionStatus.Failed("UNSUPPORTED_GLOBAL_KEY_ON_VIRTUAL_SCREEN")
        assertEquals(rejected, port.inject(PointerAction.Key(KeyEvent.KEYCODE_BACK)))
        assertEquals(rejected, port.inject(PointerAction.Key(KeyEvent.KEYCODE_HOME)))
        Mockito.verifyNoInteractions(driver)
    }

    @Test
    fun phoneUsesAccessibilityBackAndReportsRejection() = runTest {
        val port = DefaultDisplayPort(driver)
        Mockito.`when`(driver.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
            .thenReturn(true, false)
        val back = PointerAction.Key(KeyEvent.KEYCODE_BACK)
        assertEquals(ActionStatus.Done, port.inject(back))
        assertEquals(ActionStatus.Failed("ACTION_FAILED"), port.inject(back))
    }

    @Test
    fun unsupportedKeyCannotTriggerAnUnrelatedGlobalAction() = runTest {
        val port = DefaultDisplayPort(driver)
        val status = port.inject(PointerAction.Key(KeyEvent.KEYCODE_POWER))
        assertEquals(ActionStatus.Failed("UNSUPPORTED_KEY"), status)
        Mockito.verifyNoInteractions(driver)
    }
}
