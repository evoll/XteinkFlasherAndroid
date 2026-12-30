package com.xteink.flasher.flash

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Builds and parses Xteink_Flasher-compatible ESP-IDF OTA data.
 *
 * The working Windows flasher erases the whole 8 KB otadata partition and then
 * writes one select entry in sector 0:
 *   [ota_seq:4 LE] [0xFF x 24] [crc32:4 LE] [0xFF padding]
 *
 * ota_seq=1 selects app0, ota_seq=2 selects app1.
 */
object OtadataBuilder {

    const val ENTRY_SIZE = 32

    data class OtaStatus(
        val otaSeq: Long,
        val storedCrc: Long,
        val expectedCrc: Long,
        val crcValid: Boolean,
        val activeSlot: Int,
        val isErased: Boolean
    )

    fun build(slot: Int): ByteArray {
        require(slot == 0 || slot == 1) { "Slot must be 0 or 1" }

        val otaSeq = (slot + 1).toLong()
        val output = ByteArray(FlashConfig.OTADATA_SIZE) { 0xFF.toByte() }
        writeUInt32(output, 0, otaSeq)
        writeUInt32(output, 28, computeSeqCrc(otaSeq))
        return output
    }

    data class Update(val addressOffset: Int, val sequence: Long, val bytes: ByteArray)

    /** Keep the newest valid sector untouched until its replacement has been written. */
    fun planUpdate(data: ByteArray, slot: Int): Update {
        require(data.size == FlashConfig.OTADATA_SIZE && slot in 0..1)
        val entries = listOf(parseEntry(data), parseEntry(data.copyOfRange(0x1000, 0x1000 + ENTRY_SIZE)))
        val current = entries.indices.filter { entries[it].activeSlot in 0..1 }
            .maxByOrNull { entries[it].otaSeq }
        var sequence = if (current == null) (slot + 1).toLong() else entries[current].otaSeq + 1
        if ((sequence - 1) % 2 != slot.toLong()) sequence++
        require(sequence < 0xFFFFFFFFL) { "OTA sequence exhausted; manual recovery of OTA metadata required" }
        val bytes = ByteArray(0x1000) { 0xFF.toByte() }
        writeUInt32(bytes, 0, sequence)
        writeUInt32(bytes, 28, computeSeqCrc(sequence))
        return Update(if (current == 0) 0x1000 else 0, sequence, bytes)
    }

    fun parse(data: ByteArray): OtaStatus {
        require(data.size >= 32) { "Otadata must be at least 32 bytes" }

        val first = parseEntry(data)
        if (data.size < 0x1000 + ENTRY_SIZE) return first
        val second = parseEntry(data.copyOfRange(0x1000, 0x1000 + ENTRY_SIZE))
        return listOf(first, second).filter { it.activeSlot in 0..1 }.maxByOrNull { it.otaSeq }
            ?: if (!first.isErased) first else second
    }

    private fun parseEntry(data: ByteArray): OtaStatus {
        val otaSeq = readUInt32(data, 0)
        val storedCrc = readUInt32(data, 28)

        if (otaSeq == 0xFFFFFFFFL) {
            return OtaStatus(
                otaSeq = otaSeq,
                storedCrc = storedCrc,
                expectedCrc = 0,
                crcValid = true,
                activeSlot = -1,
                isErased = true
            )
        }

        val expectedCrc = computeSeqCrc(otaSeq)
        val otaState = readUInt32(data, 24)
        val valid = otaSeq != 0L && storedCrc == expectedCrc && otaState != 3L && otaState != 4L
        return OtaStatus(
            otaSeq = otaSeq,
            storedCrc = storedCrc,
            expectedCrc = expectedCrc,
            crcValid = storedCrc == expectedCrc,
            activeSlot = if (valid) ((otaSeq - 1L) % 2L).toInt() else -1,
            isErased = false
        )
    }

    private fun readUInt32(data: ByteArray, offset: Int): Long {
        return ByteBuffer.wrap(data, offset, 4)
            .order(ByteOrder.LITTLE_ENDIAN)
            .int
            .toLong() and 0xFFFFFFFFL
    }

    private fun writeUInt32(data: ByteArray, offset: Int, value: Long) {
        val bytes = ByteBuffer.allocate(4)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(value.toInt())
            .array()
        System.arraycopy(bytes, 0, data, offset, 4)
    }

    /**
     * Matches Python: binascii.crc32(struct.pack("<I", ota_seq), 0xFFFFFFFF).
     */
    private fun computeSeqCrc(otaSeq: Long): Long {
        var crc = 0L
        var value = otaSeq
        repeat(4) {
            crc = crc xor (value and 0xFFL)
            repeat(8) {
                crc = if ((crc and 1L) != 0L) {
                    (crc ushr 1) xor 0xEDB88320L
                } else {
                    crc ushr 1
                }
            }
            value = value ushr 8
        }
        return (crc xor 0xFFFFFFFFL) and 0xFFFFFFFFL
    }
}
