package com.xteink.flasher.flash

import org.junit.Assert.*
import org.junit.Test

class HardwareProbeTest {
    @Test fun restoreRegistersWhenBusIsStuck() {
        for (chip in EspChip.entries) {
            val regs = mutableMapOf(0x3FCDF07C to 3)
            val writes = mutableListOf<Int>()
            val probe = HardwareProbe({ address -> (regs[address] ?: 0).toLong() and 0xFFFFFFFFL },
                { address, value, mask ->
                    writes.add(address)
                    regs[address] = ((regs[address] ?: 0) and mask.inv()) or (value and mask)
                })
            try {
                probe.detect(chip)
                fail("Expected stuck bus")
            } catch (_: IllegalStateException) {}
            assertTrue(writes.isNotEmpty())
            assertTrue(regs.filterKeys { it != 0x3FCDF07C }.values.all { it == 0 })
        }
    }

    @Test fun c3UartTransportDoesNotTouchPins() {
        var writes = 0
        try {
            HardwareProbe({ 0L }, { _, _, _ -> writes++ }).detect(EspChip.C3)
            fail("Expected native USB restriction")
        } catch (_: IllegalStateException) {}
        assertEquals(0, writes)
    }
}
