package com.xteink.flasher.esp

import org.junit.Assert.*
import org.junit.Test

class SlipFrameBufferTest {
    @Test fun coalescedAndSplitFrames() {
        val framer = SlipFrameBuffer()
        val a = byteArrayOf(1, 0xC0.toByte(), 0xDB.toByte())
        val b = byteArrayOf(2, 3)
        val combined = SlipCodec.encode(a) + SlipCodec.encode(b)
        framer.feed(combined.copyOfRange(0, 3))
        assertNull(framer.poll())
        framer.feed(combined.copyOfRange(3, combined.size))
        assertArrayEquals(a, SlipCodec.decode(framer.poll()!!))
        assertArrayEquals(b, SlipCodec.decode(framer.poll()!!))
        assertNull(framer.poll())
    }

    @Test fun malformedEscapesAndOversizeDiscarded() {
        assertThrows(IllegalArgumentException::class.java) { SlipCodec.decode(byteArrayOf(0xDB.toByte(), 0)) }
        assertThrows(IllegalArgumentException::class.java) { SlipCodec.decode(byteArrayOf(0xDB.toByte())) }
        val framer = SlipFrameBuffer(4)
        framer.feed(SlipCodec.encode(ByteArray(5)) + SlipCodec.encode(byteArrayOf(7)))
        assertArrayEquals(byteArrayOf(7), framer.poll())
        assertNull(framer.poll())
        framer.feed(SlipCodec.encode(byteArrayOf(8)))
        framer.clear()
        assertNull(framer.poll())
    }
}
