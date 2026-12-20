package com.niki914.zafiro.app.screen

import com.niki914.zafiro.api.screen.ScreenId
import com.niki914.zafiro.api.screen.ScreenPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// 保护：延迟恢复不得抢占新会话或已切换的窗口，后台任务之间的限制不能相互解除。
class ScreenSessionsTest {
    private val sessions = ScreenSessions()
    private val window = ScreenId("vd-7")

    @Test fun onlyTheActiveOwnerMayTouchThePhoneAndListingDoesNotReserveIt() {
        sessions.begin("one", false)
        sessions.begin("two", false)
        sessions.begin("background", true)
        assertFalse(sessions.acquire("background"))
        assertTrue(sessions.available("two"))
        assertTrue(sessions.acquire("one"))
        assertFalse(sessions.acquire("two"))
        sessions.end("background")
        assertFalse(sessions.available("two"))
        sessions.end("one")
        assertTrue(sessions.acquire("two"))
    }

    @Test fun ordinaryVoiceAndAppRequestsMayUsePhoneWhilePrivateAndScheduledWorkCannot() {
        assertFalse(ScreenPolicy.backgroundOnly("voice", "Открой приложение ВкусВилл"))
        assertFalse(ScreenPolicy.backgroundOnly("parallel_phone", "Открой приложение ВкусВилл"))
        assertTrue(ScreenPolicy.backgroundOnly("parallel_task", "Проверь погоду"))
        assertTrue(ScreenPolicy.backgroundOnly("recurring_task", "Открой карты"))
        assertTrue(ScreenPolicy.backgroundOnly("overlay", "Открой карты в фоне"))
        assertTrue(ScreenPolicy.backgroundOnly("voice", "Пока я в ТГ, включи трек"))
        assertTrue(ScreenPolicy.backgroundOnly("voice", "Открой сайт во внутреннем окне"))
        assertTrue(ScreenPolicy.backgroundOnly("voice", "Open Maps without switching apps"))
    }

    @Test
    fun queuedRestoreCannotResurrectAnotherChatsPreview() {
        assertFalse(sessions.mayRestore("a", "b", window, window, visible = true))
        assertFalse(sessions.mayRestore("a", "a", ScreenId("vd-8"), window, visible = true))
        assertFalse(sessions.mayRestore("a", "a", window, window, visible = false))
    }

    @Test
    fun endingOneBackgroundTaskDoesNotRestoreAnother() {
        sessions.begin("a", true)
        sessions.begin("b", true)
        sessions.end("a")
        assertTrue(sessions.mayRestore("a", "a", window, window, visible = true))
        assertFalse(sessions.mayRestore("b", "b", window, window, visible = true))
        assertTrue(sessions.backgroundOnly("b"))
    }

    @Test fun spokenWindowRequestsKeepTheWholeTurnOffThePhone() {
        assertTrue(ScreenPolicy.backgroundOnly("voice", "Открой терминал в отдельном окне"))
        assertTrue(ScreenPolicy.backgroundOnly("voice", "Open the IDE in a background window"))
        assertFalse(ScreenPolicy.backgroundOnly("voice", "Открой второй проект"))
    }
}
