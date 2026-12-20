// 保护：同一次耳机手势的重复回调不能打断问候，也不能恢复手机麦克风。
package com.niki914.zafiro.app.trigger

import com.niki914.zafiro.app.trigger.HeadsetGesture.Action
import org.junit.Assert.assertEquals
import org.junit.Test

class HeadsetGestureTest {
    private val ready = VoiceState(active = true, ready = true, headset = true)

    @Test fun duplicateKeyguardAndSessionEventsDoNotSilenceTheGreeting() {
        val press = HeadsetGesture()
        assertEquals(Action.Start, press.accept(1000, VoiceState()))
        assertEquals(Action.Ignore, press.accept(1100, ready.copy(speaking = true)))
        assertEquals(Action.Interrupt, press.accept(2200, ready.copy(speaking = true)))
    }

    @Test fun aPausedPhoneMicIsNotResumedAsIfItWereTheHeadset() {
        val press = HeadsetGesture()
        assertEquals(Action.Ignore, press.accept(1000, ready.copy(paused = true, headset = false)))
        assertEquals(Action.Resume, press.accept(2200, ready.copy(paused = true)))
        assertEquals(Action.Ignore, press.accept(3200, ready))
    }
}
