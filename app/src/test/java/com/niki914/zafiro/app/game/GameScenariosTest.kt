package com.niki914.zafiro.app.game

import com.niki914.zafiro.app.ui.model.GameModeState
import com.niki914.zafiro.chat.game.GameDecision
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GameScenariosTest {
    @Test
    fun compareSoloAndPairedOnTheSameSixFramesWithScriptedDelays() = runTest {
        val frames = (0..5).map { GameFrame(byteArrayOf(it.toByte()), it, "none") }
        val hints = mutableListOf<String?>()
        suspend fun trial(paired: Boolean): Long {
            val start = currentTime
            val brain = GameBrain(this@runTest, { currentTime }, {},
                planner = if (paired) { frame -> delay(200L); "plan-${frame.index}" } else null,
                decide = { frame, hint ->
                    hints += hint
                    delay(if (paired) 80L else 200L)
                    GameDecision.Tap(frame.index, 0)
                },
            )
            try {
                for (frame in frames) {
                    assertEquals(GameDecision.Tap(frame.index, 0), brain.step(frame, final = false))
                }
            } finally {
                brain.close()
            }
            return currentTime - start
        }
        assertEquals(1200L, trial(false))
        assertEquals(List<String?>(6) { null }, hints)
        hints.clear()
        assertEquals(480L, trial(true))
        assertEquals(listOf(null, null, null, "plan-0", null, null), hints)
    }

    @Test
    fun soloRequiresOneProfileAndPairRequiresTwoDifferentModels() {
        val a = GameProfile("1", "a", "reason")
        val b = GameProfile("2", "b", "decision")
        val state = GameModeState(packageName = "test.game", objective = "open menu").refresh(listOf(a))
        assertTrue(state.canStart)
        val pair = state.copy(paired = true)
        assertFalse(pair.canStart)
        assertFalse(pair.refresh(listOf(a, a.copy(id = "3"))).canStart)
        val ready = pair.refresh(listOf(a, b))
        assertTrue(ready.canStart)
        assertEquals(b, ready.decision)
        assertFalse(ready.copy(running = true).canStart)
        assertEquals(a, ready.refresh(listOf(a, b), b).decision)
    }
}
