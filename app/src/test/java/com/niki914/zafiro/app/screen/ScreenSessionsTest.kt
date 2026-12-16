package com.niki914.zafiro.app.screen

import com.niki914.zafiro.api.screen.ScreenId
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// 保护：延迟恢复不得抢占新会话或已切换的窗口，后台任务之间的限制不能相互解除。
class ScreenSessionsTest {
    private val sessions = ScreenSessions()
    private val window = ScreenId("vd-7")

    @Test
    fun queuedRestoreCannotResurrectAnotherChatsPreview() {
        assertFalse(sessions.mayRestore("a", "b", window, window, visible = true))
        assertFalse(sessions.mayRestore("a", "a", ScreenId("vd-8"), window, visible = true))
        assertFalse(sessions.mayRestore("a", "a", window, window, visible = false))
    }

    @Test
    fun endingOneBackgroundTaskDoesNotRestoreAnother() {
        sessions.setBackgroundOnly("a", true)
        sessions.setBackgroundOnly("b", true)
        sessions.setBackgroundOnly("a", false)
        assertTrue(sessions.mayRestore("a", "a", window, window, visible = true))
        assertFalse(sessions.mayRestore("b", "b", window, window, visible = true))
        assertTrue(sessions.backgroundOnly("b"))
    }
}
