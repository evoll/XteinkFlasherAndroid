package com.xteink.flasher.flash

import org.junit.Assert.*
import org.junit.Test

class BoundBackupTest {
    @Test fun allModelsRoundTripAndWrongReaderRejected() {
        for (profile in FlashProfile.entries) {
            val raw = ByteArray(profile.flashSize).apply { this[0] = 123 }
            val identity = BoundBackup.identity(profile.chip, 0x12345678, 0x9ABC)
            val backup = BoundBackup.encode(raw, profile, identity)
            assertEquals(BoundBackup.FILE_SIZE, backup.size)
            val decoded = BoundBackup.decode(backup, profile)
            assertArrayEquals(raw, decoded.raw)
            assertArrayEquals(identity, decoded.identity)
            BoundBackup.requireSameDevice(identity, decoded.identity!!)
            assertThrows(IllegalArgumentException::class.java) {
                BoundBackup.requireSameDevice(identity, BoundBackup.identity(profile.chip, 0x12345679, 0x9ABC))
            }
            val other = FlashProfile.entries.first { it != profile }
            assertThrows(IllegalArgumentException::class.java) { BoundBackup.decode(backup, other) }
            backup[backup.lastIndex] = 1
            assertThrows(IllegalArgumentException::class.java) { BoundBackup.decode(backup, profile) }
            assertNull(BoundBackup.decode(raw, profile).identity)
        }
    }

    @Test fun erasedMacRejected() {
        assertThrows(IllegalArgumentException::class.java) { BoundBackup.identity(EspChip.C3, 0, 0) }
        assertThrows(IllegalArgumentException::class.java) { BoundBackup.identity(EspChip.S3, 0xFFFFFFFFL, 0xFFFF) }
    }
}
