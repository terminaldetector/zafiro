// 保护：无文本控件和长网页的搜索结果仍须指向正确窗口、节点和操作。
package com.niki914.zafiro.chat.agentic.buildin.impl

import com.niki914.zafiro.api.screen.NodeInfo
import com.niki914.zafiro.api.screen.Rect
import com.niki914.zafiro.api.screen.ScreenId
import com.niki914.zafiro.api.screen.ScreenSnapshot
import com.niki914.zafiro.api.screen.SemanticToken
import com.niki914.zafiro.api.screen.SemanticType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SemanticScreenToolsTest {
    private val label = NodeInfo(
        0, SemanticType.TEXT, "Адрес", "", Rect(0, 0, 80, 30),
        false, false, false, false, false, emptyList(),
    )
    private val input = label.copy(
        index = 7, semanticType = SemanticType.INPUT, text = "", isEditable = true,
        viewId = "url_bar", hint = "Введите адрес",
    )
    private val snapshot = ScreenSnapshot(ScreenId("vd-7"), "af2b", 100, 200, null, listOf(label, input), "")

    @Test fun browserAddressSearchCombinesRoleLocalHintAndViewIdBeforeApplyingLimit() {
        val hits = filterNodes(snapshot.nodes, listOf("АДРЕС", "URL_BAR"), true, 1, "input")
        assertEquals(listOf(7), hits.map { it.index })
        assertTrue(filterNodes(snapshot.nodes, listOf("unrelated", "url_bar"), true, 1, "input").isEmpty())
        assertEquals(listOf(7), filterNodes(snapshot.nodes, emptyList(), false, 1, "control").map { it.index })
    }

    @Test fun iconWithoutTextReturnsDescriptionAndUsableToken() {
        val icon = label.copy(index = 14, text = "", contentDesc = "New tab", isClickable = true)
        val hits = filterNodes(listOf(icon), listOf("TAB"), false, 3)
        val row = searchPayload(snapshot, hits, listOf("TAB")).lines().last()
        assertTrue("New tab" in row)
        assertEquals(SemanticToken("af2b", 14), parseToken(row.substringBefore('\t')))
    }

    @Test fun longPageShowsMatchedPassageWithoutForgingAnotherControlRow() {
        val page = label.copy(text = "start " + "a".repeat(6000) + "needle\na34_10\tbutton")
        val result = searchPayload(snapshot, listOf(page), listOf("needle"))
        assertTrue("needle" in result)
        assertFalse("start " in result)
        assertEquals(3, result.lines().size)
    }
}
