// 保护：普通权限即使被拒绝或指定了提权通道也不能触发 Root 或 Shizuku 授权。
package com.niki914.zafiro.business.permission

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class DefaultChainTest {
    private val engine = PermissionEngine(
        currentApi = 34,
        handlers = Channel.entries.associateWith { channel ->
            val state = when (channel) {
                Channel.ROOT_SHELL, Channel.SHIZUKU -> PermissionState.GRANTED
                Channel.SYSTEM_DIALOG -> PermissionState.UNAVAILABLE
                Channel.JUMP_SETTINGS -> PermissionState.DENIED_BY_USER
            }
            FakeChannelHandler(channel, requestStatus = state)
        },
    )

    private suspend fun attempts(permission: Permission, vararg scope: Channel): List<Channel> =
        engine.request(permission, chainOf(permission, scope.toList())).attempts.map { it.channel }

    @Test
    fun specialAccessOnlyOpensSystemSettingsEvenIfDenied() = runTest {
        val settings = listOf(Channel.JUMP_SETTINGS)
        assertEquals(settings, attempts(Permission.ACCESSIBILITY))
        assertEquals(settings, attempts(Permission.OVERLAY))
        assertEquals(settings, attempts(Permission.BATTERY_OPTIMIZATION))
    }

    @Test
    fun unavailableRuntimeDialogFallsBackToSystemSettings() = runTest {
        val expected = listOf(Channel.SYSTEM_DIALOG, Channel.JUMP_SETTINGS)
        assertEquals(expected, attempts(Permission.NOTIFICATION))
        assertEquals(expected, attempts(Permission.STORAGE))
    }

    @Test
    fun scopeCanNarrowButNeverElevateAnOrdinaryRequest() = runTest {
        assertEquals(emptyList(), attempts(Permission.ACCESSIBILITY, Channel.ROOT_SHELL, Channel.SHIZUKU))
        assertEquals(
            listOf(Channel.SYSTEM_DIALOG),
            attempts(Permission.NOTIFICATION, Channel.SHIZUKU, Channel.SYSTEM_DIALOG),
        )
    }

    @Test
    fun explicitAdvancedRequestsUseOnlyTheRequestedCapability() = runTest {
        assertEquals(listOf(Channel.ROOT_SHELL), attempts(Permission.ROOT))
        assertEquals(listOf(Channel.SHIZUKU), attempts(Permission.SHIZUKU))
    }
}
