package com.xteink.flasher.esp

/**
 * SLIP (Serial Line Internet Protocol) framing for ESP32 bootloader communication.
 *
 * Rules:
 *   0xC0 → 0xDB 0xDC  (escape frame delimiter)
 *   0xDB → 0xDB 0xDD  (escape escape byte)
 */
object SlipCodec {

    const val FRAME_DELIMITER: Byte = 0xC0.toByte()
    const val ESCAPE_BYTE: Byte = 0xDB.toByte()
    const val ESCAPE_FRAME_DELIMITER: Byte = 0xDC.toByte()
    const val ESCAPE_ESCAPE_BYTE: Byte = 0xDD.toByte()

    /**
     * Encode data with SLIP byte stuffing and wrap with frame delimiters.
     */
    fun encode(data: ByteArray): ByteArray {
        val buffer = ArrayList<Byte>(data.size + 8)
        buffer.add(FRAME_DELIMITER)
        for (b in data) {
            when (b) {
                FRAME_DELIMITER -> { buffer.add(ESCAPE_BYTE); buffer.add(ESCAPE_FRAME_DELIMITER) }
                ESCAPE_BYTE -> { buffer.add(ESCAPE_BYTE); buffer.add(ESCAPE_ESCAPE_BYTE) }
                else -> buffer.add(b)
            }
        }
        buffer.add(FRAME_DELIMITER)
        return buffer.toByteArray()
    }

    /**
     * Decode SLIP-escaped data (strip delimiters, unescape bytes).
     */
    fun decode(data: ByteArray): ByteArray {
        val buffer = ArrayList<Byte>(data.size)
        var i = 0
        while (i < data.size) {
            if (data[i] == ESCAPE_BYTE) {
                i++
                require(i < data.size) { "Truncated SLIP escape" }
                when (data[i]) {
                    ESCAPE_FRAME_DELIMITER -> buffer.add(FRAME_DELIMITER)
                    ESCAPE_ESCAPE_BYTE -> buffer.add(ESCAPE_BYTE)
                    else -> throw IllegalArgumentException("Invalid SLIP escape")
                }
            } else {
                buffer.add(data[i])
            }
            i++
        }
        return buffer.toByteArray()
    }
}
