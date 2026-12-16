// 保护：密码不会通过辅助标签、控件标识或搜索快照泄露；浏览器地址栏不依赖本地化文案。
package com.niki914.zafiro.accessibility.tree

import android.view.accessibility.AccessibilityNodeInfo
import com.niki914.zafiro.api.screen.SemanticType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

class ExtractedScreenToolsTest {
    private fun input(password: Boolean): ExtractedScreenTree {
        val raw = Mockito.mock(AccessibilityNodeInfo::class.java)
        Mockito.`when`(raw.isEditable).thenReturn(true)
        Mockito.`when`(raw.isPassword).thenReturn(password)
        Mockito.`when`(raw.text).thenReturn("SECRET")
        Mockito.`when`(raw.contentDescription).thenReturn("SECRET description")
        Mockito.`when`(raw.hintText).thenReturn("SECRET hint")
        Mockito.`when`(raw.viewIdResourceName).thenReturn("browser:id/SECRET_id")
        return DisplayNodeExtractor.extract(raw, 100, 200, "browser", "v")
    }

    @Test fun passwordValuesAreRemovedBeforeSerializationAndSearch() {
        val tree = input(true)
        assertFalse("SECRET" in tree.yaml)
        assertFalse("SECRET" in tree.flatNodes.single().toString())
        assertTrue("password" in tree.yaml)
    }

    @Test fun editableCustomBrowserControlExposesHintAndOnlyLocalResourceName() {
        val tree = input(false)
        val node = tree.flatNodes.single()
        assertEquals(SemanticType.INPUT, node.semanticType)
        assertEquals("SECRET_id", node.viewId)
        assertTrue("SECRET hint" in tree.yaml)
    }
}
