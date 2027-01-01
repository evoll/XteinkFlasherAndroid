package com.xteink.flasher.usb

/** Native USB Serial/JTAG sequence from esptool v4.8.1 USBJTAGSerialReset.
 * In particular, RTS must rise while DTR is still asserted, never as an atomic (1,0)->(0,1).
 */
internal object UsbResetSequence {
    fun enter(set: (Boolean, Boolean) -> Boolean, pause: (Long) -> Unit): Boolean {
        var triggerAcknowledged = false
        try {
            set(false, false)
            pause(100)
            set(true, false)
            pause(100)
            triggerAcknowledged = set(true, true)
            val releaseBoot = set(false, true)
            val repeated = set(false, true)
            triggerAcknowledged = triggerAcknowledged || releaseBoot || repeated
            pause(100)
        } finally {
            // Attempt to release both lines even if a transfer throws.
            set(false, false)
            pause(100)
        }
        return triggerAcknowledged
    }

    fun reset(set: (Boolean, Boolean) -> Boolean, pause: (Long) -> Unit, holdMs: Long = 200): Boolean {
        var asserted = false
        var released = false
        try {
            asserted = set(false, true)
            pause(holdMs)
        } finally {
            released = set(false, false)
            pause(holdMs)
        }
        return asserted && released
    }
}
