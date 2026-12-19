// 保护：重复、乱序、无效样本或持续越界时不应重复播报，恢复后再次越界必须播报。
package com.niki914.zafiro.app.watch

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class WatchRuleTest {
    private fun rule(fields: String): WatchRule =
        WatchRule.parse(Json.parseToJsonElement("""{"title":"Test",$fields}""").jsonObject)

    private val rss = """"kind":"rss","source":"https://example.org/feed""""
    private val json = """"kind":"json","source":"https://example.org/data","field":"items.1.status""""

    private fun events(fields: String, vararg values: String): List<String?> {
        val changes = WatchChanges(rule(fields))
        return values.map { changes.update(listOf(it)) }
    }

    @Test fun privateReadoutNeverSpeaksTheMatchedScreenLabel() {
        val screen = """"kind":"screen","source":"vd-1","match":"order","speak":true"""
        assertEquals("Test", rule("""$screen,"title_only":true""").readout("order 42, confidential"))
        assertEquals("Test. ready", rule(screen).readout("ready"))
        assertThrows(IllegalArgumentException::class.java) { rule("""$screen,"title_only":"bad"""") }
    }

    @Test fun pollingRejectsUnreachableFirstCheckAndOutOfRangeSchedules() {
        listOf(14 to 1, 3601 to 1440, 60 to 1, 15 to 0, 60 to 1441).forEach { (seconds, minutes) ->
            assertThrows(IllegalArgumentException::class.java) {
                rule("""$rss,"interval_seconds":$seconds,"duration_minutes":$minutes""")
            }
        }
    }

    @Test fun shortestAndLongestAllowedSchedulesBothDetectChanges() {
        listOf(15 to 1, 3600 to 1440).forEach { (seconds, minutes) ->
            val request = """$rss,"interval_seconds":$seconds,"duration_minutes":$minutes"""
            assertEquals(listOf(null, "new"), events(request, "old", "new"))
        }
    }

    @Test fun remindersNeedExplicitDurationButDoNotNeedTimeForPolling() {
        assertThrows(IllegalArgumentException::class.java) { rule(""""kind":"timer"""") }
        assertEquals(1, rule(""""kind":"timer","duration_minutes":1""").minutes)
    }

    @Test fun screenRequiresVirtualWindowAndNonEmptyKeyword() {
        assertThrows(IllegalArgumentException::class.java) { rule(""""kind":"screen","source":"phone","match":"OK"""") }
        assertThrows(IllegalArgumentException::class.java) { rule(""""kind":"screen","source":"vd-2","match":"  """") }
    }

    @Test fun thresholdConditionsMustBeFiniteAndUnambiguous() {
        listOf(""""above":"NaN"""", """"below":1e999""", """"above":2,"below":3""", """"match":"ok","below":2""")
            .forEach { condition ->
                assertThrows(IllegalArgumentException::class.java) { rule("$json,$condition") }
            }
    }

    @Test fun malformedSpeechOptionCannotEnableReadout() {
        assertThrows(IllegalArgumentException::class.java) { rule("""$rss,"speak":"yes"""") }
    }

    @Test fun headlinesCanMoveOrRepeatWithinOnePollWithoutRetriggeringSpeech() {
        val changes = WatchChanges(rule("""$rss,"match":"спорт""""))
        val polls = listOf(
            listOf("Спорт 1", "Спорт 2"),
            listOf("Спорт 2", "Спорт 1", "Погода"),
            listOf("СПОРТ 3", "СПОРТ 3", "Спорт 4"),
            listOf("Спорт 1", "СПОРТ 3"),
        )
        assertEquals(listOf(null, null, "СПОРТ 3. Спорт 4", null), polls.map(changes::update))
    }

    @Test fun screenChangesRearmWhenMatchingLabelGoesAway() {
        val rule = rule(""""kind":"screen","source":"vd-2","match":"заказ"""")
        val changes = WatchChanges(rule)
        val polls = listOf(
            listOf("Заказ принят"), listOf("Заказ принят"), listOf("Баланс", "ЗАКАЗ отправлен"),
            emptyList(), listOf("ЗАКАЗ отправлен"),
        )
        assertEquals(listOf(null, null, "ЗАКАЗ отправлен", null, "ЗАКАЗ отправлен"), polls.map(changes::update))
    }

    @Test fun strictThresholdsOnlyNotifyOnEnteringRange() {
        assertEquals(listOf(null, "11", null, null, "12"),
            events("""$json,"above":10""", "10", "11", "13", "10", "12"))
        assertEquals(listOf(null, null, null, "9", null),
            events("""$json,"below":10""", "8", "7", "10", "9", "9"))
    }

    @Test fun badPriceDoesNotResetAlreadyMatchedThreshold() {
        val changes = WatchChanges(rule("""$json,"below":10"""))
        changes.update(listOf("9"))
        assertThrows(IllegalArgumentException::class.java) { changes.update(listOf("NaN")) }
        assertEquals(listOf(null, null, "8"), listOf("7", "10", "8").map { changes.update(listOf(it)) })
    }

    @Test fun exactStatusAndUnfilteredChangesAreDistinct() {
        assertEquals(listOf(null, null, "DONE", null, null, "done"),
            events("""$json,"match":"done"""", "open", "not done", "DONE", "done", "open", "done"))
        assertEquals(listOf(null, null, "closed", "open"), events(json, "open", "open", "closed", "open"))
    }

    @Test fun nestedArrayPathSelectsOnlyTheRequestedScalar() {
        val payload = """{"items":[{"status":false},{"status":" ready "}]}"""
        assertEquals("ready", jsonValue(payload, rule(json).field))
        assertEquals("false", jsonValue(payload, "items.0.status"))
        assertThrows(IllegalStateException::class.java) { jsonValue(payload, "items.2.status") }
    }

    @Test fun nullAndCompositeValuesCannotBecomeSpokenStatuses() {
        val payload = """{"items":[{},null,[]]}"""
        for (index in 0..2) {
            assertThrows(IllegalArgumentException::class.java) { jsonValue(payload, "items.$index") }
        }
    }

    @Test fun emptyAndOversizedFieldsCannotBeReadOut() {
        fun payload(n: Int) = """{"status":"${"x".repeat(n)}"}"""
        assertThrows(IllegalArgumentException::class.java) { jsonValue(payload(0), "status") }
        assertEquals(500, jsonValue(payload(500), "status").length)
        assertThrows(IllegalArgumentException::class.java) { jsonValue(payload(501), "status") }
    }
}
