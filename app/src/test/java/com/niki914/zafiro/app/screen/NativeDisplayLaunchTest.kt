// 保护：系统拒绝、窗口关闭或目标仍在主屏时，不能误报启动成功或重复启动。
package com.niki914.zafiro.app.screen

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class NativeDisplayLaunchTest {
    @Test fun admissionUsesCurrentHeadroomAndDoesNotReserveEightSlotsPerChat() {
        val mib = 1024L * 1024
        fun capacity(n: Int, available: Long, low: Boolean = false) =
            freeWindows(n, 1220, 2712, available * mib, 256 * mib, low)
        assertEquals(4, capacity(8, 4096))
        assertEquals(0, capacity(12, 4096))
        assertEquals(0, capacity(1, 400))
        assertEquals(0, capacity(1, 4096, true))
        assertEquals(1, capacity(1, 650))
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun firstCheckDoesNotWaitForTheFullColdLaunchInterval() = runTest {
        var started = false
        val result = launchAndVerify({ if (started) NativePresence.Target else NativePresence.Pending }) {
            started = true
            true
        }
        assertEquals(StartAppResult.Ok, result)
        assertEquals(40L, testScheduler.currentTime)
    }

    @Test fun existingBrowserStillReceivesTheUrlOnceAndItsDisplayIsCheckedAgain() = runTest {
        val observations = ArrayDeque(listOf(NativePresence.Target, NativePresence.Target))
        var starts = 0
        val result = launchAndVerify({ observations.removeFirst() }, navigate = true) { starts++; true }
        assertEquals(StartAppResult.Ok, result)
        assertEquals(1, starts)
        assertEquals(0, observations.size)
    }

    @Test fun existingBrowserOnThePhoneDoesNotReceiveBackgroundNavigation() = runTest {
        val result = launchAndVerify({ NativePresence.Main }, navigate = true) { error("Do not send the URL") }
        assertEquals(StartAppResult.InUseOnMain, result)
    }

    @Test
    fun appAlreadyOnMainIsNeverMoved() = runTest {
        val result = launchAndVerify({ NativePresence.Main }) { error("Must leave the user app alone") }
        assertEquals(StartAppResult.InUseOnMain, result)
    }

    @Test
    fun systemDenialEndsTheAttemptImmediately() = runTest {
        var samples = 0
        val result = launchAndVerify({ samples++; NativePresence.Pending }) { false }
        assertEquals(StartAppResult.Failed, result)
        assertEquals(1, samples)
    }

    @Test
    fun acceptedIntentWithoutAnObservedWindowNeverReportsSuccessOrRetries() = runTest {
        var starts = 0
        val result = launchAndVerify({ NativePresence.Pending }) { starts++; true }
        assertEquals(StartAppResult.Failed, result)
        assertEquals(1, starts)
    }

    @Test
    fun onlyAnObservedTargetCompletesAnAsynchronousLaunch() = runTest {
        val samples = ArrayDeque(listOf(NativePresence.Pending, NativePresence.Pending, NativePresence.Target))
        var starts = 0
        val result = launchAndVerify({ samples.removeFirst() }) { starts++; true }
        assertEquals(StartAppResult.Ok, result)
        assertEquals(1, starts)
        assertEquals(0, samples.size)
    }

    @Test
    fun windowReleaseStopsPollingBeforeAnotherSessionAppears() = runTest {
        val samples = ArrayDeque(listOf(NativePresence.Pending, NativePresence.Unavailable, NativePresence.Target))
        val result = launchAndVerify({ samples.removeFirst() }) { true }
        assertEquals(StartAppResult.Failed, result)
        assertEquals(1, samples.size)
    }

    @Test fun transientMissingRootWaitsForProofAndNeverDuplicatesALaunch() = runTest {
        val samples = ArrayDeque(listOf(NativePresence.Transition, NativePresence.Pending,
            NativePresence.Transition, NativePresence.Target))
        var starts = 0
        val result = launchAndVerify({ samples.removeFirst() }) { starts++; true }
        assertEquals(StartAppResult.Ok, result)
        assertEquals(1, starts)
    }

    @Test fun obscuredPhoneMustNeverBeTreatedAsAnEmptyDisplay() = runTest {
        val result = launchAndVerify({ NativePresence.Transition }) { error("Unverified launch") }
        assertEquals(StartAppResult.Failed, result)
    }
}
