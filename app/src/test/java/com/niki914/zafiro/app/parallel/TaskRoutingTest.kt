// 保护：繁忙时仍能执行独立指令，条件、否定、引用和有顺序的操作不能自动拆分。
package com.niki914.zafiro.app.parallel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskRoutingTest {
    @Test fun interruptedMusicAndAppLaunchAreSeparateWithOrWithoutAnActiveTurn() {
        for (busy in listOf(false, true)) {
            val pair = TaskRouting.route("Останови музыку и включи приложени вкусвилл", busy) as TaskRoute.Parallel
            assertEquals(listOf("Останови музыку", "Открой приложение ВкусВилл"), pair.requests)
            assertTrue(TaskRouting.pauseMusic(pair.requests.first()))
            assertTrue(TaskRouting.requestsPhone(pair.requests.last()))
            assertEquals(TaskRoute.Parallel(listOf("Open Maps", "stop the music")),
                TaskRouting.route("Open Maps and stop the music.", busy))
        }
    }

    @Test fun questionsAndDependentStepsAreNeverSplitIntoIndependentActions() {
        for (text in listOf("Не останови музыку и открой ВкусВилл", "Останови музыку и потом открой карты",
            "Напиши дословно «Останови музыку и открой ВкусВилл»", "Если я дома, останови музыку и открой карты",
            "Открой карты и найди там дом", "Can you pause the music and open Maps?", "Открой фото и покажи его")) {
            assertEquals(text, TaskRoute.Main, TaskRouting.route(text, false))
            assertFalse(TaskRouting.pauseMusic(text))
        }
    }

    @Test fun busyTurnsDistinguishNewTasksFromQuestionsAndDeferrals() {
        assertEquals(TaskRoute.Dialogue, TaskRouting.route("Что с задачей?", true))
        assertEquals(TaskRoute.Deferred("открой карты"), TaskRouting.route("После задачи, открой карты", true))
        assertEquals(TaskRoute.Parallel(listOf("Открой приложение ВкусВилл")), TaskRouting.route("Ещё открой Вкус Вилл", true))
        assertFalse(TaskRouting.requestsPhone("Открой карты в фоне"))
        assertFalse(TaskRouting.requestsPhone("Open Maps in the background"))
        assertTrue(TaskRouting.requestsPhone("Открой приложение Карты"))
    }
}
