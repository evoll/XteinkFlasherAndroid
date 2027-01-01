package com.xteink.flasher.flash

/** ROM entry sequence independent of Android; a stale, re-enumerated port is never reused. */
internal object RomConnectionFlow {
    fun reboot(request: () -> Unit, close: () -> Unit) {
        try { request() } finally { close() }
    }

    fun connect(
        reopen: (String) -> Unit,
        sync: (Int) -> Boolean,
        enter: () -> Unit,
        close: () -> Unit,
        onAlreadyInRom: () -> Unit
    ) {
        close()
        try {
            reopen("before ROM entry")
            if (sync(3)) {
                onAlreadyInRom()
                return
            }
            // Native USB can disappear and return after the first Android enumeration.
            // Reclaim the live descriptor between short SYNC batches, not 150 retries
            // against a potentially detached connection. Never retry a failed write.
            repeat(2) { entry ->
                try { enter() } finally { close() }
                repeat(3) { attempt ->
                    reopen("after ROM entry ${entry + 1}, attempt ${attempt + 1}")
                    if (sync(8)) return
                    if (attempt < 2) close()
                }
                // Last failed SYNC used a fresh handle; repeat entry once on that port.
            }
            throw FlashEngine.FlashException("Bootloader sync failed after reconnecting to current USB ports. Restart the reader (hold Power), reconnect USB and retry.")
        } catch (e: Exception) {
            close()
            throw e
        }
    }
}
