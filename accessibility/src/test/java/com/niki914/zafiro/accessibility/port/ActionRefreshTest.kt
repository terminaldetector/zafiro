// 保护：操作后复用稳定样本，避免动画期间发布旧节点或不断遍历变化中的窗口。
package com.niki914.zafiro.accessibility.port

import com.niki914.zafiro.accessibility.driver.AccessibilityDriver
import com.niki914.zafiro.accessibility.tree.ExtractedScreenTree
import com.niki914.zafiro.api.screen.NodeInfo
import com.niki914.zafiro.api.screen.Rect
import com.niki914.zafiro.api.screen.SemanticType
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

@OptIn(ExperimentalCoroutinesApi::class)
class ActionRefreshTest {
    private class Probe(
        val clock: () -> Long,
        val entries: List<String?>,
        driver: AccessibilityDriver,
        val valueAt: ((Long) -> String)? = null,
    ) : A11yDisplayPort(9, driver) {
        var reads = 0
        override fun uptime() = clock() + 1000
        override fun sample(version: String): ExtractedScreenTree? {
            val index = reads++
            val label = valueAt?.invoke(clock()) ?: entries.getOrNull(index) ?: return null
            val node = NodeInfo(0, SemanticType.TEXT, label, "", Rect(0, 0, 20, 20),
                false, false, false, false, false, emptyList())
            val root = node.copy(index = -1, children = listOf(node), text = "")
            return ExtractedScreenTree(root, listOf(node), emptyMap(), "demo", version, false)
        }
    }

    @Test fun immediateUiEventPublishesChangedContentAfterTwoMatchingSamples() = runTest {
        val driver = Mockito.mock(AccessibilityDriver::class.java)
        Mockito.`when`(driver.getLastUiEventTime(9)).thenReturn(1000L)
        val port = Probe({ currentTime }, listOf("old", "new", "new"), driver)
        port.readNodes("before")
        assertEquals("new", port.readAfterAction("after").single().text)
        assertTrue(currentTime in 90L..110L && port.reads == 3)
    }

    @Test
    fun confirmedChangeUsesSecondSampleAndPublishesItsVersion() = runTest {
        val driver = Mockito.mock(AccessibilityDriver::class.java)
        Mockito.`when`(driver.getLastUiEventTime(9)).thenReturn(1000L)
        val port = Probe({ currentTime }, listOf("ready", "ready", "unexpected"), driver)
        val result = port.readAfterAction("fresh")
        assertEquals("ready", result.single().text)
        assertEquals(2, port.reads)
        assertTrue(currentTime < 180 && port.latestYaml().contains("version: \"fresh\""))
    }

    @Test
    fun missingRootAndIntermediateTextDoNotCountAsStability() = runTest {
        val driver = Mockito.mock(AccessibilityDriver::class.java)
        val port = Probe({ currentTime }, listOf("old", null, "old", "new", "new"), driver)
        assertEquals("new", port.readAfterAction("next").single().text)
        assertEquals(5, port.reads)
        assertTrue(port.latestYaml().contains("new"))
    }

    @Test
    fun stableChangeWithoutEventsSkipsExtraDwell() = runTest {
        val driver = Mockito.mock(AccessibilityDriver::class.java)
        val port = Probe({ currentTime }, listOf("old", "new", "new"), driver)
        port.readNodes("before")

        assertEquals("new", port.readAfterAction("after").single().text)
        assertEquals(3, port.reads)
        assertTrue(currentTime in 50L..90L)
    }

    @Test
    fun eventBetweenMatchingSamplesInvalidatesTheFirstSample() = runTest {
        val driver = Mockito.mock(AccessibilityDriver::class.java)
        Mockito.`when`(driver.getLastUiEventTime(9)).thenAnswer {
            if (currentTime < 75L) 0L else 1075L
        }
        val port = Probe({ currentTime }, listOf("old", "loading", "loading", "ready", "ready"), driver)
        port.readNodes("before")

        assertEquals("ready", port.readAfterAction("next").single().text)
        assertTrue(currentTime >= 75L + A11yDisplayPort.EVENT_QUIET_PERIOD_MS)
    }

    @Test
    fun unchangedEarlySampleDoesNotHideDelayedUpdate() = runTest {
        val driver = Mockito.mock(AccessibilityDriver::class.java)
        val port = Probe({ currentTime }, emptyList(), driver) { if (it < 230) "old" else "new" }
        port.readNodes("before")

        assertEquals("new", port.readAfterAction("after").single().text)
        assertTrue(currentTime >= 280L)
    }

    @Test
    fun silentUnchangedScreenIsVerifiedWithoutAnExtraTreeWalk() = runTest {
        val driver = Mockito.mock(AccessibilityDriver::class.java)
        val port = Probe({ currentTime }, emptyList(), driver) { "old" }
        port.readNodes("before")

        assertEquals("old", port.readAfterAction("after").single().text)
        assertEquals(3, port.reads)
        assertTrue(currentTime >= 250L)
    }

    @Test
    fun lateEventWakesTheSilentFallbackButRequiresTwoFreshSamples() = runTest {
        val driver = Mockito.mock(AccessibilityDriver::class.java)
        Mockito.`when`(driver.getLastUiEventTime(9)).thenAnswer {
            if (currentTime < 55L) 0L else 1055L
        }
        val port = Probe({ currentTime }, emptyList(), driver) { if (it < 55) "old" else "ready" }
        port.readNodes("before")

        assertEquals("ready", port.readAfterAction("after").single().text)
        assertEquals(4, port.reads)
        assertTrue(currentTime in 195L..220L)
    }

    @Test
    fun nonstopEventsBoundWaitingAndOnlyReadAtDeadline() = runTest {
        val driver = Mockito.mock(AccessibilityDriver::class.java)
        Mockito.`when`(driver.getLastUiEventTime(9)).thenAnswer { 1000L + currentTime }
        val port = Probe({ currentTime }, listOf("latest"), driver)
        assertEquals("latest", port.readAfterAction("final").single().text)
        assertEquals(1, port.reads)
        assertEquals(2000L, currentTime)
    }
}
