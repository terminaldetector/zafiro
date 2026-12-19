// 保护：设备噪声、双语识别和停顿不能截断指令，也不能让已经完成的句子一直等待。
package com.niki914.zafiro.app.trigger

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceEndpointTest {
    private val gate = VoiceEndpoint(16_000)

    private fun prime(text: String, rms: Float = 0.002f) {
        repeat(10) { gate.accept(text, false, rms, 960) }
    }

    @Test fun stableCompleteSpeechInSteadyBackgroundNoiseNeedsNoSecondPause() {
        val text = "открой GitHub"
        prime(text, 0.04f)
        assertTrue(gate.accept(text, true, 0.04f, 960))
        assertTrue(transcriptWaitMs(text) == 0L)
    }

    @Test fun suddenSoundDefersResetUntilTheOtherDecoderCanReportSpeech() {
        val text = "проверь расписание"
        prime(text)
        assertFalse(gate.accept(text, true, 0.08f, 960))
        val waitingForEnglish = phraseEnd(text, true, "check my calendar", false)
        assertFalse((1..10).any { gate.accept(text, waitingForEnglish, 0.002f, 960) })
    }

    @Test fun aPauseAfterNegationIsHeldEvenIfBothDecodersVoteToEnd() {
        for (text in listOf("а теперь не.", "please don’t.", "но только", "открой")) {
            gate.reset()
            prime(text)
            assertFalse(gate.accept(text, true, 0.002f, 960))
            assertTrue((1..10).any { gate.accept(text, true, 0.002f, 960) })
        }
    }

    @Test fun aLateLanguageChangeCannotBorrowStabilityFromTheEarlierTranscript() {
        prime("проверь расписание")
        val revised = "check the calendar"
        assertFalse(gate.accept(revised, true, 0.002f, 960))
        assertTrue((1..10).any { gate.accept(revised, true, 0.002f, 960) })
    }
}
