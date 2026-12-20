// A built-in microphone, an output-only device or a second headset must not verify as the chosen input.
package com.niki914.zafiro.app.trigger

import android.media.AudioDeviceInfo
import org.junit.Assert.*
import org.junit.Test

class HeadsetRouteTest {
    @Test fun musicOutputCannotProveAHeadsetMicrophoneIsPresent() {
        assertFalse(headsetType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP))
        assertFalse(headsetType(AudioDeviceInfo.TYPE_WIRED_HEADPHONES))
        assertFalse(matchingMic(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BUILTIN_MIC, "", ""))
    }

    @Test fun routingAcceptsPairedPortsButRejectsAnotherKnownAddress() {
        val type = AudioDeviceInfo.TYPE_BLE_HEADSET
        assertTrue(matchingMic(type, type, "a", "a"))
        assertTrue(matchingMic(type, type, "", ""))
        assertFalse(matchingMic(type, type, "a", "b"))
    }
}
