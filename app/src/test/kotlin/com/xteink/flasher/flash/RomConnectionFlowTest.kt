package com.xteink.flasher.flash

import org.junit.Assert.*
import org.junit.Test

class RomConnectionFlowTest {
    private class Fake {
        val events = mutableListOf<String>()
        var port = "stale"
        var manualRom = false
        var failOpen = false
        var failSync = false
        var delayedSync = 0

        fun connect() = RomConnectionFlow.connect(
            reopen = { stage ->
                check(port == "closed")
                events += stage
                if (failOpen) error("No current USB serial port")
                port = "current"
            },
            sync = { tries ->
                check(port == "current")
                events += "sync:$tries"
                if (tries == 3) manualRom else !failSync && delayedSync-- <= 0
            },
            enter = {
                check(port == "current")
                events += "DTR/RTS"
                port = "stale"
            },
            close = { port = "closed"; events += "close" },
            onAlreadyInRom = { events += "already ROM" }
        )
    }

    @Test fun rebootAlwaysClosesEvenWhenUsbDisappears() {
        var closed = 0
        RomConnectionFlow.reboot(request = {}, close = { closed++ })
        try {
            RomConnectionFlow.reboot(request = { error("USB disconnected") }, close = { closed++ })
            fail("Expected failure")
        } catch (_: IllegalStateException) {}
        assertEquals(2, closed)
    }

    @Test fun afterRebootNeverSendsDtrToOldClaimedHandle() {
        val fake = Fake()
        fake.connect()
        assertEquals(listOf("close", "before ROM entry", "sync:3", "DTR/RTS", "close",
            "after ROM entry 1, attempt 1", "sync:8"), fake.events)
        assertEquals("current", fake.port)
    }

    @Test fun manualRomSkipsReset() {
        val fake = Fake().apply { manualRom = true }
        fake.connect()
        assertEquals(listOf("close", "before ROM entry", "sync:3", "already ROM"), fake.events)
    }

    @Test fun unavailablePortNeverTriggersDtr() {
        val fake = Fake().apply { failOpen = true }
        try { fake.connect(); fail("Expected failure") } catch (_: IllegalStateException) {}
        assertEquals(listOf("close", "before ROM entry", "close"), fake.events)
        assertEquals("closed", fake.port)
    }

    @Test fun delayedEnumerationReopensPortBeforeNextSync() {
        val fake = Fake().apply { delayedSync = 1 }
        fake.connect()
        assertTrue(fake.events.contains("after ROM entry 1, attempt 2"))
        assertEquals(1, fake.events.count { it == "DTR/RTS" })
        assertEquals("current", fake.port)
    }

    @Test fun failedSyncClosesConnectionForRetry() {
        val fake = Fake().apply { failSync = true }
        try { fake.connect(); fail("Expected failure") } catch (_: FlashEngine.FlashException) {}
        assertEquals("closed", fake.port)
        assertEquals("close", fake.events.last())
    }
}
