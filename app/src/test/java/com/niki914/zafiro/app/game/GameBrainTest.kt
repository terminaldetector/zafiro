package com.niki914.zafiro.app.game

import com.niki914.zafiro.chat.game.GameDecision
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GameBrainTest {
    @Test
    fun executorCompletesWhilePlannerWaitsAndConsumesAdviceAtMostOnce() = runTest {
        val requests = mutableListOf<Int>()
        val plans = mutableListOf<String?>()
        val reply = CompletableDeferred<String>()
        var metrics = GameMetrics()
        val brain = GameBrain(backgroundScope, { currentTime }, { metrics = it },
            planner = { frame ->
                requests += frame.index
                reply.await()
            },
            decide = { _, plan ->
                plans += plan
                GameDecision.Tap(5, 7)
            },
        )
        val first = async { brain.step(frame(0), final = false) }
        runCurrent()

        assertEquals(listOf(0), requests)
        assertTrue(first.isCompleted)
        assertTrue(metrics.planning)
        assertEquals(GameDecision.Tap(5, 7), first.await())

        reply.complete("Inspect the board")
        runCurrent()
        assertFalse(metrics.planning)
        brain.step(frame(1), final = false)
        brain.step(frame(2), final = true)
        runCurrent()

        assertEquals(listOf(null, "Inspect the board", null), plans)
        assertEquals(1, metrics.plansUsed)
        assertEquals(listOf(0), requests)
    }

    @Test
    fun singleModelMakesDecisionsWithoutAdvisorAndReturnsExecutorFailure() = runTest {
        val brain = GameBrain(backgroundScope, { currentTime },
            onMetrics = { assertFalse(it.planning) },
            planner = null,
            decide = { frame, hint ->
                assertNull(hint)
                if (frame.index == 0) GameDecision.Tap(1, 2) else null
            },
        )

        assertEquals(GameDecision.Tap(1, 2), brain.step(frame(0), final = false))
        assertNull(brain.step(frame(1), final = true))
    }

    @Test
    fun dropsAdviceThatIsTooOldOrTooManyFramesBehind() = runTest {
        for ((nextFrame, waitMs) in listOf(1 to 15_001L, 4 to 0L)) {
            var metrics = GameMetrics()
            val brain = GameBrain(backgroundScope, { currentTime }, { metrics = it },
                planner = { "Use this advice" },
                decide = { _, plan ->
                    assertNull(plan)
                    null
                },
            )
            brain.step(frame(0), final = false)
            runCurrent()
            advanceTimeBy(waitMs)
            brain.step(frame(nextFrame), final = true)

            assertEquals(1, metrics.missedPlans)
            assertEquals(0, metrics.plansUsed)
        }
    }

    @Test
    fun plannerErrorDoesNotStopExistingOrLaterDecisions() = runTest {
        var metrics = GameMetrics()
        val brain = GameBrain(backgroundScope, { currentTime }, { metrics = it },
            planner = { error("provider unavailable") },
            decide = { _, plan ->
                assertNull(plan)
                GameDecision.Tap(1, 2)
            },
        )

        assertEquals(GameDecision.Tap(1, 2), brain.step(frame(0), final = false))
        runCurrent()
        assertEquals(1, metrics.missedPlans)
        assertFalse(metrics.planning)
        assertEquals(GameDecision.Tap(1, 2), brain.step(frame(1), final = false))
    }

    @Test
    fun closeCancelsAdvisorAndCancellingExecutorProducesNoDecision() = runTest {
        val plannerEnded = CompletableDeferred<Unit>()
        val executorEnded = CompletableDeferred<Unit>()
        val brain = GameBrain(backgroundScope, { currentTime }, {},
            planner = {
                try {
                    awaitCancellation()
                } finally {
                    plannerEnded.complete(Unit)
                }
            },
            decide = { _, _ ->
                try {
                    awaitCancellation()
                } finally {
                    executorEnded.complete(Unit)
                }
            },
        )
        val step = async { brain.step(frame(0), final = false) }
        runCurrent()

        step.cancelAndJoin()
        brain.close()
        runCurrent()

        assertTrue(step.isCancelled)
        assertTrue(executorEnded.isCompleted)
        assertTrue(plannerEnded.isCompleted)
    }

    private fun frame(index: Int) = GameFrame(png = byteArrayOf(1), index = index, previous = "none")
}
