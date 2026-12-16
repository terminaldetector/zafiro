package com.niki914.zafiro.app.parallel

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class RecurringTaskTest {
    private val card = RecurringTask("abc", "Check status", 60, false, 0, owner = "chat", job = 52100).proposed()

    @Test fun aProposedScheduleCannotBeExecutedEvenManually() {
        assertFalse(card.canRun(false))
        assertFalse(card.canRun(true))
        assertFalse(card.belongsTo("another"))
        assertFalse(card.belongsTo(""))
        assertTrue(card.belongsTo("chat"))
    }

    @Test fun persistedScheduleHasAPeriodAndCanBePausedOrReproposed() {
        val active = card.scheduled(5000)
        assertEquals(3605000L, active.next)
        val restored = Json.decodeFromString<RecurringTask>(Json.encodeToString(active))
        assertEquals(active, restored)
        assertTrue(restored.canRun(false))
        val paused = restored.paused()
        assertTrue(paused.canRun(true))
        assertFalse(paused.canRun(false))
        assertFalse(paused.proposed().canRun(false))
    }

    @Test fun noOverlappingExecutionsWhileActiveOrAwaitingApproval() {
        for (status in listOf("running", "approval")) {
            val task = card.scheduled(123).copy(status = status)
            assertFalse(task.canRun(true))
            assertFalse(task.canRun(false))
        }
    }
}
