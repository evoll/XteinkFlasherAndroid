package com.xteink.flasher.flash

import org.junit.Assert.*
import org.junit.Test

class OperationCancellationTest {
    @Test fun cancelBeforeErasePreventsWrite() {
        val gate = OperationCancellation()
        assertTrue(gate.request())
        assertThrows(FlashEngine.FlashCancelledException::class.java) { gate.beginDestructive() }
        gate.reset()
        gate.check()
        gate.beginDestructive()
        assertFalse(gate.request())
        gate.check()
        gate.reset()
        assertTrue(gate.request())
    }
}
