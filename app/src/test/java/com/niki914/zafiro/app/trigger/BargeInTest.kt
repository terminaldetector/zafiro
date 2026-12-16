package com.niki914.zafiro.app.trigger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BargeInTest {
    @Test fun mediaPauseIsNotMistakenForAnInstructionToStopSpeaking() {
        val gate = BargeIn(true)
        assertEquals("stop the music and open Maps", gate.command("stop the music and open Maps"))
        assertEquals("стоп музыка", gate.command("стоп музыка"))
        assertEquals("", gate.command("стоп"))
    }

    @Test fun echoAndShortNoiseNeverStopOrResubmitPlayback() {
        val gate = BargeIn(true)
        val audio = PlaybackReference("Зефир, посмотри статус задачи")
        repeat(5) {
            assertFalse(gate.accepts(audio, "зефир посмотри", false))
            assertFalse(gate.accepts(audio, "какой", false))
        }
        assertFalse(gate.accepts(audio, "статус задачи", true))
    }

    @Test fun stableNovelSpeechInterruptsWithEchoCancellation() {
        val gate = BargeIn(true)
        val audio = PlaybackReference("Finding a route.")
        assertFalse(gate.accepts(audio, "How much", false))
        assertTrue(gate.accepts(audio, "How much longer?", false))
        assertEquals("How much longer?", gate.command("How much longer?"))
    }

    @Test fun automaticWithoutEchoCancellationAlsoSupportsCue() {
        val gate = BargeIn(false)
        val audio = PlaybackReference("Поиск ещё выполняется.")
        repeat(3) { assertFalse(gate.accepts(audio, "сколько ещё ждать", false)) }
        assertTrue(gate.accepts(audio, "сколько ещё ждать", false))
        assertTrue(gate.accepts(audio, "Зефир, что с задачей?", true))
        assertEquals("что с задачей?", gate.command("Зефир, что с задачей?"))
        assertEquals("", gate.command("Stop."))
        assertEquals("Stop the task.", gate.command("Stop the task."))
        assertEquals("Stop recording", gate.command("Stop recording"))
        assertEquals("what happened?", gate.command("Zephyr, what happened?"))
    }

    @Test fun echoedPrefixNeverBecomesPartOfTheNewCommand() {
        val gate = BargeIn(false)
        val audio = PlaybackReference("Checking tickets and dates")
        assertTrue(gate.accepts(audio, "tickets and dates how much longer", true))
        assertEquals("how much longer", gate.command("tickets and dates how much longer"))
        assertEquals("статус задачи", stripWakeWord("Зефир, статус задачи"))
    }

    @Test fun noisyRussianSelfTranscriptionIsNotAnInterruption() {
        val gate = BargeIn(true)
        val playback = PlaybackReference("Я проверяю обновления в приложении. Скоро будет готово.")
        for (text in listOf("я проверяю обновление в прило", "я проверяю обновление в приложении скоро будет готова")) {
            repeat(6) { assertFalse(gate.accepts(playback, text, false)) }
            assertFalse(gate.accepts(playback, text, true))
        }
    }
}
