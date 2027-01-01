package com.xteink.flasher.flash

/** Prefer the upstream reset for the actual ROM transport; never select WDT
 * merely from GPIO0 on native USB Serial/JTAG. The legacy 1.1.5 path is opt-in. */
internal object S3ResetPolicy {
    const val USB_OTG = 3
    const val USB_SERIAL_JTAG = 4

    enum class Path { NATIVE_RTS, OTG_WATCHDOG, LEGACY_FLASH_END_RTS }

    fun select(console: Int, spiBootStrapHigh: Boolean, legacy: Boolean): Path = when {
        legacy -> Path.LEGACY_FLASH_END_RTS
        console == USB_OTG && !spiBootStrapHigh -> Path.OTG_WATCHDOG
        else -> Path.NATIVE_RTS
    }
}
