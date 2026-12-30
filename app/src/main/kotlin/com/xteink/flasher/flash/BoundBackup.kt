package com.xteink.flasher.flash

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** Optional versioned device-bound backup. Raw BIN remains separately supported. */
object BoundBackup {
    const val HEADER_SIZE = 80
    const val FILE_SIZE = FlashConfig.FLASH_SIZE + HEADER_SIZE
    private val MAGIC = "XTEINKB1".toByteArray(Charsets.US_ASCII)

    data class Decoded(val raw: ByteArray, val identity: ByteArray?)

    private fun modelId(profile: FlashProfile): Int = when (profile) {
        FlashProfile.X3 -> 1
        FlashProfile.X4 -> 2
        FlashProfile.X4_CLASSIC -> 3
        FlashProfile.X4_PRO -> 4
    }

    /** Factory base MAC from read-only eFuse words, in network byte order. */
    fun identity(chip: EspChip, macLow: Long, macHigh: Long): ByteArray {
        val value = ((macHigh and 0xFFFFL) shl 32) or (macLow and 0xFFFFFFFFL)
        require(value != 0L && value != 0xFFFFFFFFFFFFL) { "Factory identity unavailable" }
        val mac = ByteArray(6) { i -> (value ushr ((5-i)*8)).toByte() }
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(chip.imageId.toByte())
        return digest.digest(mac)
    }

    fun encode(raw: ByteArray, profile: FlashProfile, identity: ByteArray): ByteArray {
        require(raw.size == profile.flashSize && identity.size == 32)
        val out = ByteArray(FILE_SIZE)
        ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN).apply {
            put(MAGIC)
            put(modelId(profile).toByte())
            put(profile.chip.imageId.toByte())
            putShort(0)
            putInt(raw.size)
            put(identity)
            put(MessageDigest.getInstance("SHA-256").digest(raw))
        }
        raw.copyInto(out, HEADER_SIZE)
        return out
    }

    fun decode(file: ByteArray, profile: FlashProfile): Decoded {
        if (file.size == profile.flashSize) return Decoded(file, null)
        require(file.size == FILE_SIZE && file.copyOfRange(0, 8).contentEquals(MAGIC)) { "Invalid backup size or format" }
        val input = ByteBuffer.wrap(file).order(ByteOrder.LITTLE_ENDIAN)
        require((file[8].toInt() and 255) == modelId(profile) && (file[9].toInt() and 255) == profile.chip.imageId) { "Backup was made for a different model" }
        require(input.getShort(10).toInt() == 0 && input.getInt(12) == profile.flashSize) { "Invalid backup header" }
        val identity = file.copyOfRange(16, 48)
        val raw = file.copyOfRange(HEADER_SIZE, file.size)
        val digest = MessageDigest.getInstance("SHA-256").digest(raw)
        require(digest.contentEquals(file.copyOfRange(48, HEADER_SIZE))) { "Backup SHA-256 mismatch" }
        return Decoded(raw, identity)
    }

    fun requireSameDevice(expected: ByteArray, actual: ByteArray) {
        require(expected.contentEquals(actual)) { "Backup belongs to a different physical reader; restore refused" }
    }
}
