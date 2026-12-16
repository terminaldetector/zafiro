// 保护：息屏任务保持 CPU 活跃但不会点亮显示屏。
package com.niki914.zafiro.app.wakelock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeDemandTest {

    @Test
    fun mcpServingAloneHoldsCpuWithoutScreenOn() {
        val demands = AgentWakeLockController.demandsOf(
            agentKeepScreenOn = true,
            anyAgentRunning = false,
            mcpKeepScreenOn = true,
            mcpRunning = true,
        )

        assertEquals(setOf(WakeDemand.McpServing), demands)
        assertTrue("任一需求都应持有 CPU 锁", demands.isNotEmpty())
        assertFalse("MCP 调用不应强制屏幕常亮", demands.any { it.needsScreenOn })
    }

    @Test
    fun agentRunningNeedsScreenOnAndNoDemandReleasesEverything() {
        val agentOnly = AgentWakeLockController.demandsOf(
            agentKeepScreenOn = true,
            anyAgentRunning = true,
            mcpKeepScreenOn = true,
            mcpRunning = false,
        )
        assertEquals(setOf(WakeDemand.AgentRunning), agentOnly)
        assertTrue(agentOnly.any { it.needsScreenOn })

        val none = AgentWakeLockController.demandsOf(
            agentKeepScreenOn = true,
            anyAgentRunning = false,
            mcpKeepScreenOn = true,
            mcpRunning = false,
        )
        assertTrue("无需求时必须释放锁", none.isEmpty())

    }

    @Test
    fun screenOffWorkHoldsOnlyCpu() {
        val bothOff = AgentWakeLockController.demandsOf(
            agentKeepScreenOn = false,
            anyAgentRunning = true,
            mcpKeepScreenOn = false,
            mcpRunning = true,
        )
        assertEquals(setOf(WakeDemand.BackgroundWork), bothOff)
        assertFalse(bothOff.any { it.needsScreenOn })
    }
}
