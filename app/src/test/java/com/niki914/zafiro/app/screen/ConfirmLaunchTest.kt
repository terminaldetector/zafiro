// Prevent false success after an Android launch request or reading a phone after it locks.
package com.niki914.zafiro.app.screen

import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ConfirmLaunchTest {
    @Test fun onlyAnObservedTargetCountsAsLaunchEvidence() = runTest {
        var probes = 0
        assertTrue(confirmLaunch({ true }, { ++probes == 2 }))
        assertEquals(2, probes)
        assertFalse(confirmLaunch({ true }, { false }))
    }

    @Test fun permissionLossDuringProbeInvalidatesEvenAPositiveMatch() = runTest {
        var allowed = true
        assertFalse(confirmLaunch({ allowed }, { allowed = false; true }))
        assertFalse(confirmLaunch({ allowed }, { error("must not probe a locked phone") }))
    }
}
