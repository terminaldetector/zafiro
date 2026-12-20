// 保护：长语音跨窗口时不能重发、丢字或把否定、停止指令变成确认。
package com.niki914.zafiro.app.trigger

import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class VoiceRefinementTest {
    @Test fun uninterruptedDictationPreservesEverySampleAcrossQuietSplits() = runTest {
        val audio = FloatArray(16_000 * 43) { (it + 1).toFloat() }
        audio.fill(0f, 16_000 * 14, 16_000 * 15)
        val buffer = VoiceSegment()
        buffer.append(audio)
        val spans = mutableListOf<Int>()
        var offset = 0
        val text = transcribePhrase(requireNotNull(buffer.take())) { chunk ->
            check(chunk.indices.all { i -> chunk[i] == audio[offset + i] })
            spans.add(chunk.size)
            offset += chunk.size
            "part" + spans.size
        }
        assertEquals("part1 part2 part3", text)
        assertTrue(spans.first() in 14 * 16_000..15 * 16_000 && spans.all { it <= 18 * 16_000 })
        assertEquals(audio.size, offset)
    }

    @Test fun emptyMiddleChunkFallsBackToTheEntireLiveTranscript() = runTest {
        var count = 0
        val second = transcribePhrase(FloatArray(16_000 * 47)) {
            if (++count == 2) "..." else "Отправляй"
        }
        val original = "Составь письмо, пока не отправляй, покажи мне"
        assertEquals(original, refinedText(original, second))
    }

    @Test fun audioTemporariesAreWipedEvenOnFailure() = runTest {
        var captured: FloatArray? = null
        val result = runCatching {
            transcribePhrase(FloatArray(16_000 * 19) { 0.1f }) {
                captured = it
                error("unavailable")
            }
        }
        assertTrue(result.isFailure)
        assertTrue(requireNotNull(captured).all { it == 0f })
    }

    @Test fun aSecondNegationCannotDisappearBehindTheFirstOne() {
        val ru = "Нет, не отправляй"
        val en = "No, do not send it"
        assertEquals(ru, refinedText(ru, "Нет, отправляй."))
        assertEquals(en, refinedText(en, "No, send it."))
    }

    @Test fun noiseCannotInventAPlayerKeyOrFlipItsDirectionOnTheSecondPass() {
        assertEquals("третий трек", refinedText("третий трек", "Следующий трек."))
        assertEquals("предыдущий трек", refinedText("предыдущий трек", "Следующий трек."))
        assertEquals("не включай музыку", refinedText("не включай музыку", "Включи музыку."))
    }

    @Test fun briefStopsCannotTurnIntoAffirmationsOrOrdinaryChat() {
        assertEquals("стоп", refinedText("стоп", "Да."))
        assertEquals("останови запись", refinedText("останови запись", "Установи запись."))
        assertEquals("проверь", refinedText("проверь", "…"))
    }

    @Test fun onlyConfidentStandaloneControlsCanSkipRefinement() {
        val good = floatArrayOf(-.3f, -.6f)
        assertFalse(needsRefinement("останови музыку", good, ""))
        assertFalse(needsRefinement("how many tasks", good, ""))
        assertTrue(needsRefinement("play music", floatArrayOf(-1.8f), ""))
    }

    @Test fun ambiguousPlayerRequestsStillGetASecondPass() {
        val scores = floatArrayOf(-.4f)
        assertTrue(needsRefinement("play music", scores, "не включай музыку"))
        assertTrue(needsRefinement("останови музыку и открой приложение", scores, ""))
        assertTrue(needsRefinement("play music?", scores, ""))
    }
}
