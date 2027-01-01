package com.xteink.flasher.flash

enum class EspChip(val displayName: String, val imageId: Int, private val magic: Set<Long>) {
    C3("ESP32-C3", 5, setOf(0x6921506FL, 0x1B31506FL, 0x4881606FL, 0x4361606FL)),
    S3("ESP32-S3", 9, setOf(0x9L));

    companion object {
        fun fromMagic(value: Long): EspChip? = entries.firstOrNull { value in it.magic }
    }
}

/** Separate model choices even when their flash geometry is identical. */
enum class FlashProfile(val title: String, val chip: EspChip, val app1Address: Int, val appSlotSize: Int) {
    X3("Xteink X3", EspChip.C3, 0x650000, 0x640000),
    X4("Xteink X4", EspChip.C3, 0x650000, 0x640000),
    X4_CLASSIC("Xteink X4 Classic", EspChip.S3, 0x7F0000, 0x7E0000),
    X4_PRO("Xteink X4 Pro", EspChip.S3, 0x7F0000, 0x7E0000);

    val flashSize: Int get() = FlashConfig.FLASH_SIZE

    fun slotAddress(slot: Int): Int = when (slot) {
        0 -> FlashConfig.APP0_ADDR
        1 -> app1Address
        else -> throw IllegalArgumentException("Slot must be 0 or 1")
    }
}

object FlashConfig {
    const val BOOTLOADER_ADDR = 0x000000
    const val PARTITIONS_ADDR = 0x008000
    const val OTADATA_ADDR = 0x00E000
    const val OTADATA_SIZE = 0x2000
    const val APP0_ADDR = 0x010000
    const val FLASH_SIZE = 0x1000000
    const val SECTOR_SIZE = 0x1000

    /** Standard capacity codes from esptool 4.8.1 (including alternate 0x3x series). */
    fun is16MiBJedec(id: Long): Boolean = (id and 0xFFL) !in setOf(0L, 0xFFL) &&
        ((id ushr 16) and 0xFFL) in setOf(0x18L, 0x38L)
}
