// Protect against false volume changes, lost questions and replay of player commands in follow-ups.
package com.niki914.zafiro.app.trigger

import com.niki914.zafiro.app.parallel.PlayerAction
import com.niki914.zafiro.app.parallel.ShiftRequest
import com.niki914.zafiro.app.parallel.TaskRouting
import com.niki914.zafiro.app.watch.BriefTopic
import org.junit.Assert.*
import org.junit.Test

class ShiftRequestTest {
    @Test fun oneMixedUtteranceDispatchesOnlyTheNamedKeyAndKeepsEveryQuestion() {
        val text = "Музыку потише что с заказом, что в телеге и build status"
        val check = requireNotNull(ShiftRequest.parse(text))
        assertEquals(BriefTopic.entries.toSet(), check.topics)
        assertEquals(PlayerAction.Quieter, TaskRouting.mediaIntent(text))
        assertNull(TaskRouting.mediaIntent(check.question))
    }

    @Test fun spokenFollowUpKeepsTheQuestionAboutTheBuild() {
        assertEquals(setOf(BriefTopic.Build), ShiftRequest.parse("А что со сборкой?")?.topics)
        assertEquals(setOf(BriefTopic.Telegram), ShiftRequest.parse("А что в телеге?")?.topics)
    }

    @Test fun negativesDictationAndDependentActionsStayIntact() {
        for (text in listOf("Не делай музыку громче и проверь заказ", "если заказ готов, включи музыку",
            "напиши в телегу музыку тише и статус заказа", "прочитай сообщение в Telegram",
            "следующий трек и предыдущий трек и сводка смены", "пауза и закрой заказ")) {
            assertNull(text, ShiftRequest.parse(text))
            assertNull(text, TaskRouting.mediaIntent(text))
        }
    }

    @Test fun secondPassCannotTurnAStatusCheckIntoMediaOrLoseAClause() {
        val plain = "статус заказа"
        val mixed = "проверь статус заказа и сделай музыку тише"
        assertEquals(plain, refinedText(plain, mixed))
        assertEquals(mixed, refinedText(mixed, "музыку тише"))
        assertTrue(needsRefinement(mixed, floatArrayOf(-0.2f), "do not"))
    }

    @Test fun referenceAcrossTrackChangeReadsOnlyThePreviousTopic() {
        val focus = BriefFocus()
        focus.remember(setOf(BriefTopic.Build), 0)
        assertNull(focus.followUp("следующий трек", 1_000))
        assertEquals(setOf(BriefTopic.Build), focus.followUp("А сейчас?", 10_000))
        assertNull(focus.followUp("А сейчас?", 70_000))
    }

    @Test fun unrelatedRequestBreaksTheReference() {
        val focus = BriefFocus()
        focus.remember(setOf(BriefTopic.Order), 0)
        focus.followUp("Где ближайший магазин?", 10)
        assertNull(focus.followUp("что изменилось", 20))
    }
}
