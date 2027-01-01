package com.xteink.flasher.flash

import org.junit.Assert.assertEquals
import org.junit.Test

class S3ResetPolicyTest {
    @Test fun nativeSerialNeverUsesWatchdogForEitherStrap() {
        for (strap in listOf(false, true)) {
            assertEquals(S3ResetPolicy.Path.NATIVE_RTS,
                S3ResetPolicy.select(S3ResetPolicy.USB_SERIAL_JTAG, strap, false))
        }
    }

    @Test fun watchdogOnlyForOtgWithLowBootStrap() {
        assertEquals(S3ResetPolicy.Path.OTG_WATCHDOG, S3ResetPolicy.select(3, false, false))
        assertEquals(S3ResetPolicy.Path.NATIVE_RTS, S3ResetPolicy.select(3, true, false))
        assertEquals(S3ResetPolicy.Path.NATIVE_RTS, S3ResetPolicy.select(0, false, false))
    }

    @Test fun legacyIsExplicitAndOverridesTransport() {
        assertEquals(S3ResetPolicy.Path.LEGACY_FLASH_END_RTS, S3ResetPolicy.select(4, false, true))
        assertEquals(S3ResetPolicy.Path.LEGACY_FLASH_END_RTS, S3ResetPolicy.select(3, true, true))
    }
}
