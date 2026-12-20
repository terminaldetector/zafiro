// 保护：音量增强不得溢出或反转波形，空白问候语必须静默。
package com.niki914.zafiro.app.trigger

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class VoiceOutputTest {
    @Test fun blankGreetingStaysSilentWhileMalformedSettingsFallBackToTheReplyLanguage() {
        assertEquals("", VoiceOutput.parse("""{"greeting":"  "}""").opening(false))
        assertEquals("Слушаю.", VoiceOutput.parse("{").opening(false))
        assertEquals(12, VoiceOutput.parse("""{"gain_db":999}""").gainDb)
    }

    @Test fun realtimeAndPiperGainAgreeWithoutWrappingLoudPeaks() {
        val pcm = ByteBuffer.allocate(10).order(ByteOrder.LITTLE_ENDIAN)
        val input = shortArrayOf(-32768, -1024, 0, 1024, 32767)
        pcm.asShortBuffer().put(input)
        val samples = FloatArray(input.size) { input[it] / 32768f }
        val gain = VoiceGain(12)
        gain.amplify(pcm.array())
        gain.amplify(samples)
        val actual = FloatArray(input.size) { pcm.short / 32768f }
        assertArrayEquals(samples, actual, .00004f)
        assertTrue(actual[0] < -.95f && actual[4] > .95f)
        assertTrue(actual[1] < -.12f && actual[2] == 0f && actual[3] > .12f)
    }

    @Test fun disablingBoostLeavesEvenFullScalePcmUntouched() {
        val input = byteArrayOf(0, -128, -1, 127)
        val unchanged = input.clone()
        VoiceGain(0).amplify(input)
        assertArrayEquals(unchanged, input)
    }
}
