package com.xteink.flasher.flash

/** Boot behavior is a firmware/device choice, not a flash-success criterion. */
enum class S3BootMode(val label: String) {
    MANUAL_POWER("Manual Power (recommended)"),
    NATIVE_AUTO("Automatic (native RTS)"),
    LEGACY_COMPATIBILITY("Compatibility (1.1.5)")
}

/** Prefer the upstream reset for the actual ROM transport; never select WDT
 * merely from GPIO0 on native USB Serial/JTAG. The legacy 1.1.5 path is opt-in. */
internal object S3ResetPolicy {
    const val USB_OTG = 3
    const val USB_SERIAL_JTAG = 4

    enum class Path { MANUAL_POWER, NATIVE_RTS, OTG_WATCHDOG, LEGACY_FLASH_END_RTS }

    fun select(console: Int, spiBootStrapHigh: Boolean, mode: S3BootMode): Path = when {
        mode == S3BootMode.MANUAL_POWER -> Path.MANUAL_POWER
        mode == S3BootMode.LEGACY_COMPATIBILITY -> Path.LEGACY_FLASH_END_RTS
        console == USB_OTG && !spiBootStrapHigh -> Path.OTG_WATCHDOG
        else -> Path.NATIVE_RTS
    }
}
