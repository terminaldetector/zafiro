// Protect against pocket taps, diagonal moves and slow drags skipping tracks.
package com.niki914.zafiro.app.overlay

import org.junit.Assert.*
import org.junit.Test

class LineSwipeTest {
    @Test fun ambiguousMovementDoesNotDispatchAnything() {
        assertNull(lineSwipe(12f, -4f, 90))
        assertNull(lineSwipe(-57f, 41f, 160))
        assertNull(lineSwipe(81f, 10f, 900))
    }

    @Test fun mediaAndSpeechRemainOnSeparateAxesWithMinorDrift() {
        assertEquals(LineSwipe.Next, lineSwipe(-64f, 9f, 270))
        assertEquals(LineSwipe.Previous, lineSwipe(64f, -8f, 270))
        assertEquals(LineSwipe.Silence, lineSwipe(-6f, 50f, 270))
        assertEquals(LineSwipe.Brief, lineSwipe(10f, -40f, 170))
    }
}
