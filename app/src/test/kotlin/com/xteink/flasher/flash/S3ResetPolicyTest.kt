package com.xteink.flasher.flash

import org.junit.Assert.assertEquals
import org.junit.Test

class S3ResetPolicyTest {
    @Test fun nativeSerialNeverUsesWatchdogForEitherStrap() {
        for (strap in listOf(false, true)) {
            assertEquals(S3ResetPolicy.Path.NATIVE_RTS,
                S3ResetPolicy.select(S3ResetPolicy.USB_SERIAL_JTAG, strap, S3BootMode.NATIVE_AUTO))
        }
    }

    @Test fun watchdogOnlyForOtgWithLowBootStrap() {
        assertEquals(S3ResetPolicy.Path.OTG_WATCHDOG, S3ResetPolicy.select(3, false, S3BootMode.NATIVE_AUTO))
        assertEquals(S3ResetPolicy.Path.NATIVE_RTS, S3ResetPolicy.select(3, true, S3BootMode.NATIVE_AUTO))
        assertEquals(S3ResetPolicy.Path.NATIVE_RTS, S3ResetPolicy.select(0, false, S3BootMode.NATIVE_AUTO))
    }

    @Test fun manualPowerNeverRequestsAReset() {
        for (console in listOf(0, 3, 4)) for (strap in listOf(false, true)) {
            assertEquals(S3ResetPolicy.Path.MANUAL_POWER, S3ResetPolicy.select(console, strap, S3BootMode.MANUAL_POWER))
        }
    }

    @Test fun legacyIsExplicitAndOverridesTransport() {
        assertEquals(S3ResetPolicy.Path.LEGACY_FLASH_END_RTS, S3ResetPolicy.select(4, false, S3BootMode.LEGACY_COMPATIBILITY))
        assertEquals(S3ResetPolicy.Path.LEGACY_FLASH_END_RTS, S3ResetPolicy.select(3, true, S3BootMode.LEGACY_COMPATIBILITY))
    }
}
