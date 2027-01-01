package com.xteink.flasher.flash

import com.xteink.flasher.esp.EspCommand
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

class FirmwareValidationTest {
    private fun image(chip: EspChip, size: Int = 48) = ByteArray(size).apply {
        this[0] = 0xE9.toByte()
        this[1] = 1
        this[12] = chip.imageId.toByte()
        this[28] = 4 // one four-byte zero segment
        this[47] = 0xEF.toByte()
    }

    private fun tableFromCsv(file: String): ByteArray {
        val lines = requireNotNull(javaClass.getResourceAsStream("/partitions/$file"))
            .bufferedReader().use { it.readLines() }.filter { it.isNotBlank() && !it.startsWith("#") }
        val table = ByteArray(0x1000) { 0xFF.toByte() }
        val buf = ByteBuffer.wrap(table).order(ByteOrder.LITTLE_ENDIAN)
        val subtypes = mapOf("nvs" to 2, "ota" to 0, "ota_0" to 0x10, "ota_1" to 0x11, "littlefs" to 0x83, "spiffs" to 0x82, "coredump" to 3)
        lines.forEachIndexed { index, line ->
            val field = line.split(",")
            val i = index * 32
            buf.putShort(i, 0x50AA.toShort())
            buf.put(i+2, (if (field[1] == "app") 0 else 1).toByte())
            buf.put(i+3, subtypes.getValue(field[2]).toByte())
            buf.putInt(i+4, field[3].removePrefix("0x").toInt(16))
            buf.putInt(i+8, field[4].removePrefix("0x").toInt(16))
            buf.putInt(i+28, 0)
        }
        val marker = lines.size * 32
        buf.putShort(marker, 0xEBEB.toShort())
        val digest = MessageDigest.getInstance("MD5").digest(table.copyOfRange(0, marker))
        digest.copyInto(table, marker + 16)
        return table
    }

    @Test fun modelGeometry() {
        for (profile in listOf(FlashProfile.X3, FlashProfile.X4)) {
            assertEquals(0x650000, profile.slotAddress(1))
            assertEquals(0x640000, profile.appSlotSize)
            assertEquals(EspChip.C3, profile.chip)
        }
        for (profile in listOf(FlashProfile.X4_CLASSIC, FlashProfile.X4_PRO)) {
            assertEquals(0x10000, profile.slotAddress(0))
            assertEquals(0x7F0000, profile.slotAddress(1))
            assertEquals(0x7E0000, profile.appSlotSize)
            assertEquals(0xFD0000, profile.slotAddress(1) + profile.appSlotSize)
        }
    }

    @Test fun chipDetection() {
        for (magic in listOf(0x6921506FL, 0x1B31506FL, 0x4881606FL, 0x4361606FL)) {
            assertEquals(EspChip.C3, EspChip.fromMagic(magic))
        }
        assertEquals(EspChip.S3, EspChip.fromMagic(9))
        assertNull(EspChip.fromMagic(0))
    }

    @Test fun suppliedTables() {
        val classic = tableFromCsv("X4Classic_partition-table.csv")
        val pro = tableFromCsv("X4Pro_partition-table.csv")
        assertArrayEquals(classic, pro)
        FirmwareValidation.partitionTable(classic, FlashProfile.X4_CLASSIC)
        FirmwareValidation.partitionTable(pro, FlashProfile.X4_PRO)
        assertThrows(IllegalArgumentException::class.java) {
            FirmwareValidation.partitionTable(pro, FlashProfile.X4)
        }
    }

    @Test fun legacyC3Table() {
        val table = tableFromCsv("X4C3_documented-layout.csv")
        FirmwareValidation.partitionTable(table, FlashProfile.X3)
        FirmwareValidation.partitionTable(table, FlashProfile.X4)
        assertThrows(IllegalArgumentException::class.java) {
            FirmwareValidation.partitionTable(table, FlashProfile.X4_PRO)
        }
    }

    @Test fun wrongChipAndOversizeRejected() {
        FirmwareValidation.image(image(EspChip.S3), FlashProfile.X4_PRO, 0x7E0000, "app")
        FirmwareValidation.image(image(EspChip.C3), FlashProfile.X4, 0x640000, "app")
        assertThrows(IllegalArgumentException::class.java) {
            FirmwareValidation.image(image(EspChip.C3), FlashProfile.X4_PRO, 0x7E0000, "app")
        }
        assertThrows(IllegalArgumentException::class.java) {
            FirmwareValidation.image(image(EspChip.S3, 0x7E0001), FlashProfile.X4_PRO, 0x7E0000, "app")
        }
        assertThrows(IllegalArgumentException::class.java) {
            FirmwareValidation.fullImage(ByteArray(1), FlashProfile.X4_PRO)
        }
    }

    @Test fun corruptImageRejected() {
        val profile = FlashProfile.X4_PRO
        val valid = image(profile.chip)
        FirmwareValidation.image(valid, profile, profile.appSlotSize, "app")
        for (bad in listOf(valid.copyOf(47), valid.clone().apply { this[1] = 0 },
            valid.clone().apply { this[32] = 1 }, valid.clone().apply { this[31] = 127 })) {
            assertThrows(IllegalArgumentException::class.java) {
                FirmwareValidation.image(bad, profile, profile.appSlotSize, "app")
            }
        }
        val hashed = valid.copyOf(80).apply { this[23] = 1 }
        MessageDigest.getInstance("SHA-256").digest(hashed.copyOf(48)).copyInto(hashed, 48)
        FirmwareValidation.image(hashed, profile, profile.appSlotSize, "app")
        hashed[79] = (hashed[79].toInt() xor 1).toByte()
        assertThrows(IllegalArgumentException::class.java) {
            FirmwareValidation.image(hashed, profile, profile.appSlotSize, "app")
        }
    }

    @Test fun slotStructureRejectsOutOfBoundsSegments() {
        val profile = FlashProfile.X4_PRO
        val valid = image(profile.chip)
        FirmwareValidation.slotStructure(profile, "slot") { offset, size -> valid.copyOfRange(offset, offset + size) }
        valid[31] = 127
        assertThrows(IllegalArgumentException::class.java) {
            FirmwareValidation.slotStructure(profile, "slot") { offset, size -> valid.copyOfRange(offset, offset + size) }
        }
    }

    @Test fun otaUpdatePreservesPreviousSector() {
        val raw = OtadataBuilder.build(0)
        val first = raw.copyOfRange(0, 0x1000)
        val update = OtadataBuilder.planUpdate(raw, 1)
        assertEquals(0x1000, update.addressOffset)
        assertEquals(2L, update.sequence)
        update.bytes.copyInto(raw, update.addressOffset)
        assertArrayEquals(first, raw.copyOfRange(0, 0x1000))
        assertEquals(1, OtadataBuilder.parse(raw).activeSlot)
        val next = OtadataBuilder.planUpdate(raw, 0)
        assertEquals(0, next.addressOffset)
        assertEquals(3L, next.sequence)
        next.bytes.copyInto(raw, next.addressOffset)
        assertEquals(0, OtadataBuilder.parse(raw).activeSlot)
        raw[28] = (raw[28].toInt() xor 1).toByte()
        assertEquals(1, OtadataBuilder.parse(raw).activeSlot)
    }

    @Test fun corruptTableRejected() {
        val table = tableFromCsv("X4Pro_partition-table.csv")
        table[15] = 0
        assertThrows(IllegalArgumentException::class.java) {
            FirmwareValidation.partitionTable(table, FlashProfile.X4_PRO)
        }
    }

    @Test fun romPackets() {
        assertEquals(20, EspCommand.buildFlashBeginPayload(1024, 1, 1024, 0).size)
        assertArrayEquals(byteArrayOf(0, 0, 0, 0), EspCommand.buildFlashEndPayload(0))
        assertArrayEquals(byteArrayOf(1, 0, 0, 0), EspCommand.buildFlashEndPayload(1))
        assertNull(EspCommand.parseResponse(byteArrayOf(0, 8, 2, 0, 0, 0, 0, 0, 0, 0)))
        assertTrue(EspCommand.parseResponse(byteArrayOf(1, 8, 4, 0, 0, 0, 0, 0, 0, 0, 0, 0))!!.success)
    }

    @Test fun otaSecondSector() {
        val ota = OtadataBuilder.build(0)
        OtadataBuilder.build(1).copyOfRange(0, 32).copyInto(ota, 0x1000)
        assertEquals(1, OtadataBuilder.parse(ota).activeSlot)
        ota[0x1000 + 28] = (ota[0x1000 + 28].toInt() xor 1).toByte()
        assertEquals(0, OtadataBuilder.parse(ota).activeSlot)
    }

    @Test fun allFourFullBackupsAndCrossFamilyRejection() {
        for (profile in FlashProfile.entries) {
            val table = when (profile) {
                FlashProfile.X3, FlashProfile.X4 -> "X4C3_documented-layout.csv"
                FlashProfile.X4_CLASSIC -> "X4Classic_partition-table.csv"
                FlashProfile.X4_PRO -> "X4Pro_partition-table.csv"
            }
            val raw = ByteArray(profile.flashSize) { 0xFF.toByte() }
            image(profile.chip).copyInto(raw, 0)
            tableFromCsv(table).copyInto(raw, FlashConfig.PARTITIONS_ADDR)
            assertThrows(IllegalArgumentException::class.java) { FirmwareValidation.fullImage(raw, profile) }
            image(profile.chip).copyInto(raw, profile.slotAddress(0))
            // An erased second slot is valid only when at least one app exists.
            FirmwareValidation.fullImage(raw, profile)
            image(profile.chip).copyInto(raw, profile.slotAddress(1))
            FirmwareValidation.fullImage(raw, profile)
            val wrong = if (profile.chip == EspChip.C3) FlashProfile.X4_PRO else FlashProfile.X4
            assertThrows(IllegalArgumentException::class.java) { FirmwareValidation.fullImage(raw, wrong) }
            raw[profile.slotAddress(1) + 12] = wrong.chip.imageId.toByte()
            assertThrows(IllegalArgumentException::class.java) { FirmwareValidation.fullImage(raw, profile) }
        }
    }

    @Test fun alternateS3SpiffsAndExactCapacity() {
        val spiffs = tableFromCsv("X4Pro_stock-spiffs-layout.csv")
        FirmwareValidation.partitionTable(spiffs, FlashProfile.X4_PRO)
        FirmwareValidation.partitionTable(spiffs, FlashProfile.X4_CLASSIC)
        assertThrows(IllegalArgumentException::class.java) { FirmwareValidation.partitionTable(spiffs, FlashProfile.X3) }
        assertTrue(FlashConfig.is16MiBJedec(0x1840EFL))
        assertTrue(FlashConfig.is16MiBJedec(0x3840EFL))
        assertFalse(FlashConfig.is16MiBJedec(0x1740EFL))
        assertFalse(FlashConfig.is16MiBJedec(0x1940EFL))
        assertFalse(FlashConfig.is16MiBJedec(0xFFFFFFL))
        assertFalse(FlashConfig.is16MiBJedec(0x180000L))
        assertArrayEquals(byteArrayOf(0,0,0,0,0,0,0,1,0,0,0,0,0,0,0,0),
            EspCommand.buildFlashMd5Payload(0, 0x1000000))
    }

    @Test fun wrongDataPartitionRejectedEvenWithCorrectOta() {
        val table = tableFromCsv("X4C3_documented-layout.csv")
        // Change data partition type and recompute checksum: wrong layout, not corrupt checksum.
        table[4 * 32 + 3] = 0x83.toByte()
        MessageDigest.getInstance("MD5").digest(table.copyOfRange(0, 6 * 32))
            .copyInto(table, 6 * 32 + 16)
        assertThrows(IllegalArgumentException::class.java) { FirmwareValidation.partitionTable(table, FlashProfile.X4) }
    }
}
