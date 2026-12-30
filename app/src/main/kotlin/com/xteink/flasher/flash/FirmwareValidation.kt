package com.xteink.flasher.flash

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** Fail closed before writing a firmware image or using a fixed OTA layout. */
object FirmwareValidation {
    fun header(data: ByteArray, profile: FlashProfile, label: String, offset: Int = 0) {
        require(offset >= 0 && data.size - offset >= 24) { "$label has a truncated header" }
        require(u8(data[offset]) == 0xE9) { "$label is not an ESP application/bootloader image" }
        require(u8(data[offset + 1]) in 1..16) { "$label has an invalid segment count" }
        val chipId = u8(data[offset + 12]) or (u8(data[offset + 13]) shl 8)
        require(chipId == profile.chip.imageId) { "$label chip ID $chipId does not match ${profile.chip.displayName}" }
        require(u8(data[offset + 23]) in 0..1) { "$label has an invalid hash flag" }
    }

    fun image(data: ByteArray, profile: FlashProfile, maxSize: Int, label: String, offset: Int = 0) {
        require(offset >= 0 && data.size - offset in 24..maxSize) { "$label has an invalid size" }
        header(data, profile, label, offset)
        val buffer = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        var cursor = offset + 24
        var checksum = 0xEF
        var payloadBytes = 0L
        repeat(u8(data[offset + 1])) {
            require(data.size - cursor >= 8) { "$label has a truncated segment header" }
            val length = buffer.getInt(cursor + 4).toLong() and 0xFFFFFFFFL
            cursor += 8
            require(length <= data.size - cursor) { "$label has a truncated segment" }
            payloadBytes += length
            val end = cursor + length.toInt()
            while (cursor < end) checksum = checksum xor u8(data[cursor++])
        }
        require(payloadBytes > 0) { "$label contains no segment payload" }
        val checksumIndex = offset + ((cursor - offset) or 15)
        require(checksumIndex < data.size && u8(data[checksumIndex]) == checksum) { "$label checksum mismatch or missing checksum" }
        if (u8(data[offset + 23]) == 1) {
            val end = checksumIndex + 1
            require(data.size - end >= 32) { "$label has a truncated SHA-256" }
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(data, offset, end - offset)
            require(digest.digest().contentEquals(data.copyOfRange(end, end + 32))) { "$label SHA-256 mismatch" }
        }
        // Trailing partition padding or vendor metadata is not interpreted as another image.
    }

    /** Fast remote validation: checks segment boundaries and required trailer, not payload hashes. */
    fun slotStructure(profile: FlashProfile, label: String, read: (Int, Int) -> ByteArray) {
        val head = read(0, 24)
        header(head, profile, label)
        var cursor = 24
        var payloadBytes = 0L
        repeat(u8(head[1])) {
            require(cursor <= profile.appSlotSize - 8) { "$label segment header exceeds slot" }
            val part = read(cursor, 8)
            require(part.size == 8) { "$label truncated segment header" }
            val length = ByteBuffer.wrap(part).order(ByteOrder.LITTLE_ENDIAN).getInt(4).toLong() and 0xFFFFFFFFL
            cursor += 8
            require(length <= profile.appSlotSize - cursor) { "$label segment exceeds slot" }
            payloadBytes += length
            cursor += length.toInt()
        }
        require(payloadBytes > 0) { "$label contains no segment payload" }
        val end = (cursor or 15) + 1 + if (u8(head[23]) == 1) 32 else 0
        require(end <= profile.appSlotSize) { "$label trailer exceeds slot" }
    }

    private data class Partition(val type: Int, val subtype: Int, val offset: Int, val size: Int)
    private fun u8(b: Byte) = b.toInt() and 0xFF

    fun partitionTable(data: ByteArray, profile: FlashProfile) {
        require(data.size in 32..0x1000 && data.size % 32 == 0) { "Invalid partition table size" }
        val buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        val parts = mutableListOf<Partition>()
        var terminated = false
        for (i in 0 until data.size step 32) {
            val magic = buf.getShort(i).toInt() and 0xFFFF
            if (magic == 0xFFFF) {
                require(data.copyOfRange(i, data.size).all { u8(it) == 0xFF }) { "Invalid partition padding" }
                terminated = true
                break
            }
            if (magic == 0xEBEB) {
                require(data.copyOfRange(i + 2, i + 16).all { u8(it) == 0xFF }) { "Invalid partition MD5 marker" }
                val md5 = MessageDigest.getInstance("MD5").digest(data.copyOfRange(0, i))
                require(md5.contentEquals(data.copyOfRange(i + 16, i + 32))) { "Partition table MD5 mismatch" }
                require(data.copyOfRange(i + 32, data.size).all { u8(it) == 0xFF }) { "Invalid partition padding" }
                terminated = true
                break
            }
            require(magic == 0x50AA) { "Invalid partition entry magic" }
            val p = Partition(u8(data[i + 2]), u8(data[i + 3]), buf.getInt(i + 4), buf.getInt(i + 8))
            require(p.offset >= 0x9000 && p.size > 0 && p.offset.toLong() + p.size <= FlashConfig.FLASH_SIZE) { "Partition outside flash" }
            require(p.offset % 0x1000 == 0 && p.size % 0x1000 == 0) { "Unaligned partition" }
            require(parts.none { p.offset < it.offset + it.size && it.offset < p.offset + p.size }) { "Overlapping partitions" }
            parts.add(p)
        }
        require(terminated) { "Missing partition table terminator" }
        val required = setOf(
            Partition(1, 0, FlashConfig.OTADATA_ADDR, FlashConfig.OTADATA_SIZE),
            Partition(0, 0x10, FlashConfig.APP0_ADDR, profile.appSlotSize),
            Partition(0, 0x11, profile.app1Address, profile.appSlotSize)
        )
        require(parts.containsAll(required)) { "OTA geometry does not match ${profile.title}" }
        require(parts.count { it.type == 0 && it.subtype in 0x10..0x1F } == 2) { "Unexpected OTA slot count" }
        val common = required + Partition(1, 2, 0x9000, 0x5000)
        val expected = if (profile.chip == EspChip.S3) {
            // Supplied CSVs use LittleFS; a separate real Pro dump uses SPIFFS.
            setOf(0x82, 0x83).map { fs ->
                common + setOf(Partition(1, fs, 0xFD0000, 0x14000), Partition(1, 3, 0xFE4000, 0x1C000))
            }
        } else {
            listOf(common + setOf(Partition(1, 0x82, 0xC90000, 0x360000), Partition(1, 3, 0xFF0000, 0x10000)))
        }
        require(expected.any { parts.size == it.size && parts.toSet() == it }) {
            "Partition table does not match the supported layout for ${profile.title}"
        }
    }

    fun fullImage(data: ByteArray, profile: FlashProfile) {
        require(data.size == profile.flashSize) { "Full flash image must be exactly 16 MiB" }
        image(data.copyOfRange(0, FlashConfig.PARTITIONS_ADDR), profile, FlashConfig.PARTITIONS_ADDR, "Bootloader")
        partitionTable(data.copyOfRange(FlashConfig.PARTITIONS_ADDR, FlashConfig.PARTITIONS_ADDR + 0x1000), profile)
        // Backups may have one erased slot; every populated application must target the chip.
        var populated = 0
        for (slot in 0..1) {
            val start = profile.slotAddress(slot)
            if ((data[start].toInt() and 0xFF) != 0xFF) {
                image(data.copyOfRange(start, start + profile.appSlotSize), profile, profile.appSlotSize, "app$slot")
                populated++
            } else {
                // A partially erased header is not a valid populated slot.
                require((start until start + 24).all { u8(data[it]) == 255 }) { "Invalid erased app$slot header" }
            }
        }
        require(populated > 0) { "Backup contains no populated application slot" }
    }
}
