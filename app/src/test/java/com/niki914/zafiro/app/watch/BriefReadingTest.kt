// Protect against stale statuses, announcing private fields and treating finished builds as successful.
package com.niki914.zafiro.app.watch

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

class BriefReadingTest {
    @Test fun initialPollInformsTheSummaryWithoutAnAlertAndRejectsAmbiguousRows() {
        val rule = WatchRule.parse(Json.parseToJsonElement(
            """{"kind":"screen","brief":"order","title":"Order","source":"vd-7","match":"Статус"}"""
        ).jsonObject)
        val changes = WatchChanges(rule)
        assertNull(changes.update(listOf("Статус заказа: в сборке")))
        assertEquals("preparing", changes.briefValue?.key)
        assertEquals("ready", changes.update(listOf("Статус заказа: готов")))
        changes.update(listOf("Статус заказа: готов", "Статус заказа: отменён"))
        assertNull(changes.briefValue)
    }

    @Test fun noCustomerFieldsOrMessageBodiesBecomeSpeech() {
        assertNull(BriefTopic.Order.decode("Заказ не готов"))
        assertNull(BriefTopic.Order.decode("Статус: готов, код 2345"))
        assertNull(BriefTopic.Telegram.decode("Непрочитанные: 12, вызови клиента"))
        assertEquals(7, BriefTopic.Telegram.decode("Непрочитанных сообщений: 7")?.count)
    }

    @Test fun expiredOrLatePollsAreNotReportedAsCurrent() {
        val reading = BriefReading(requireNotNull(BriefTopic.Build.decode("completed")), 100)
        assertEquals("completed", reading.current(101, 30, 200)?.key)
        assertNull(reading.current(200, 30, 200))
        assertNull(reading.current(122000, 3600, 900000))
    }
}
