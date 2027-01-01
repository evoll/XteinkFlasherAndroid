package com.xteink.flasher.flash

import com.xteink.flasher.esp.EspCommandExecutor

/** Call only with read-only operations, before cancellation is locked for erase. */
internal object ReadOnlyRetry {
    fun <T> once(read: () -> T, reconnect: (EspCommandExecutor.EspException) -> Unit): T {
        try { return read() }
        catch (failed: EspCommandExecutor.EspException) {
            reconnect(failed)
            return read()
        }
    }
}
