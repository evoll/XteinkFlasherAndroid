package com.xteink.flasher.flash

import com.xteink.flasher.esp.EspCommandExecutor
import org.junit.Assert.*
import org.junit.Test

class ReadOnlyRetryTest {
    @Test fun reconnectBeforeRetriedRead() {
        val events = mutableListOf<String>()
        val result = ReadOnlyRetry.once({
            events.add("read")
            if (events.size == 1) throw EspCommandExecutor.EspException("SPI_READ timeout")
            42
        }) { events.add("reconnect") }
        assertEquals(42, result)
        assertEquals(listOf("read", "reconnect", "read"), events)
    }

    @Test fun neverRetriesStructuralFailure() {
        var reconnects = 0
        try {
            ReadOnlyRetry.once({ throw IllegalArgumentException("Invalid partition table") }) { reconnects++ }
            fail("Expected structural error")
        } catch (_: IllegalArgumentException) {}
        assertEquals(0, reconnects)
    }

    @Test fun neverRetriesMoreThanOnce() {
        var reads = 0
        var reconnects = 0
        try {
            ReadOnlyRetry.once({
                reads++
                throw EspCommandExecutor.EspException("SPI_READ timeout")
            }) { reconnects++ }
            fail("Expected transport error")
        } catch (_: EspCommandExecutor.EspException) {}
        assertEquals(2, reads)
        assertEquals(1, reconnects)
    }
}
