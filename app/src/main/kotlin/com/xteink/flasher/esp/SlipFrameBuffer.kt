package com.xteink.flasher.esp

import java.io.ByteArrayOutputStream

/** Persistent, bounded SLIP framer; a USB read may contain several frames or fragments. */
internal class SlipFrameBuffer(private val maxFrameBytes: Int = 128 * 1024) {
    private val pending = ArrayDeque<ByteArray>()
    private val current = ByteArrayOutputStream()
    private var inFrame = false
    private var overflow = false

    fun clear() {
        pending.clear()
        current.reset()
        inFrame = false
        overflow = false
    }

    fun feed(chunk: ByteArray) {
        for (byte in chunk) {
            if (byte == SlipCodec.FRAME_DELIMITER) {
                if (inFrame && !overflow && current.size() > 0) {
                    if (pending.size >= 64) pending.removeFirst()
                    pending.addLast(current.toByteArray())
                }
                current.reset()
                inFrame = true
                overflow = false
            } else if (inFrame && !overflow) {
                if (current.size() >= maxFrameBytes) {
                    overflow = true
                    current.reset()
                } else current.write(byte.toInt())
            }
        }
    }

    fun poll(): ByteArray? = pending.removeFirstOrNull()
}
