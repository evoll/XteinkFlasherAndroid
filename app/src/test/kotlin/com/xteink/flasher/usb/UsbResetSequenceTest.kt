package com.xteink.flasher.usb

import org.junit.Assert.*
import org.junit.Test

class UsbResetSequenceTest {
    @Test fun nativeEntryHasIntermediateBothAsserted() {
        val states = mutableListOf<Pair<Boolean, Boolean>>()
        assertTrue(UsbResetSequence.enter({ d, r -> states.add(d to r); true }, {}))
        assertEquals(listOf(false to false, true to false, true to true, false to true,
            false to true, false to false), states)
    }

    @Test fun failedTriggerIsNotAcknowledgedByIdle() {
        assertFalse(UsbResetSequence.enter({ _, r -> !r }, {}))
    }

    @Test fun resetReleasesBothLinesEvenWhenAssertionThrows() {
        val states = mutableListOf<Pair<Boolean, Boolean>>()
        try {
            UsbResetSequence.reset({ d, r ->
                states.add(d to r)
                if (r) error("detached")
                true
            }, {})
            fail("Expected transfer error")
        } catch (_: IllegalStateException) {}
        assertEquals(listOf(false to true, false to false), states)
    }
}
