package com.niki914.zafiro.app.trigger

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// 保护：屏幕休眠不能延长话筒会话，并行对话中的网络等待也不应触发闲置关闭。
class VoiceExpiryTest {
    @Test
    fun waitingForParallelReplyIsNotIdleEvenAfterTheTaskEnds() {
        val listening = VoiceState(active = true, ready = true)
        assertFalse(voiceExpired(900_000L, 600_000L, listening, answering = true))
        assertTrue(voiceExpired(900_000L, 600_000L, listening, answering = false))
    }

    @Test
    fun realElapsedLimitOverridesActiveWorkAfterSleep() {
        val active = VoiceState(active = true, ready = true, working = true)
        assertFalse(voiceExpired(3_599_999L, 0L, active, answering = true))
        assertTrue(voiceExpired(3_600_000L, 0L, active, answering = true))
    }
}
