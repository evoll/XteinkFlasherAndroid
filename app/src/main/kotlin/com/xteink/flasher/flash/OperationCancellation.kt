package com.xteink.flasher.flash

/** Cancellation is allowed before erase, never while a destructive transaction is in progress. */
internal class OperationCancellation {
    private var cancelled = false
    private var destructive = false

    @Synchronized fun reset() {
        cancelled = false
        destructive = false
    }

    @Synchronized fun request(): Boolean {
        if (destructive) return false
        cancelled = true
        return true
    }

    @Synchronized fun check() {
        if (cancelled) throw FlashEngine.FlashCancelledException()
    }

    @Synchronized fun beginDestructive() {
        check()
        destructive = true
    }
}
