package com.xteink.flasher.flash

/** Observed factory serial prefixes, not a complete manufacturer-issued model registry. */
object ModelDetection {
    // ESP32-S3 BLOCK_USR_DATA, read-only shadow registers (ESP-IDF eFuse register map).
    const val S3_USER_WORD0 = 0x6000707C
    const val S3_USER_WORD1 = 0x60007080

    data class Hardware(val c3Scores: Pair<Int, Int>? = null, val touch: Boolean = false, val classicImu: Boolean = false)
    data class Result(val chip: EspChip, val profile: FlashProfile?, val prefix: String?,
                      val evidence: String = "", val conflict: Boolean = false)

    /** Read only the model prefix: never retrieve or log the full unique serial number. */
    fun decodeS3Prefix(first: Long, second: Long): String? {
        val bytes = listOf(first, second).flatMap { word ->
            (0..3).map { shift -> ((word ushr (8 * shift)) and 0xFF).toInt() }
        }
        if (bytes.any { it !in 0x30..0x39 && it !in 0x41..0x5A }) return null
        return bytes.map { it.toChar() }.joinToString("")
    }

    fun classify(chip: EspChip, prefix: String?, hardware: Hardware = Hardware()): Result {
        if (chip == EspChip.C3) {
            val scores = hardware.c3Scores
            val profile = when {
                scores == null -> null
                scores.first >= 2 && scores.second >= 2 -> FlashProfile.X3
                scores.first == 0 && scores.second == 0 -> FlashProfile.X4
                else -> null
            }
            return Result(chip, profile, null, "I2C fingerprint: ${scores ?: "unavailable"}")
        }
        val factory = when (prefix) {
            "X4BB02CN" -> FlashProfile.X4_CLASSIC
            "X4CB02EN", "X4CB02CN" -> FlashProfile.X4_PRO
            else -> null
        }
        val live = when {
            hardware.touch && !hardware.classicImu -> FlashProfile.X4_PRO
            hardware.classicImu && !hardware.touch -> FlashProfile.X4_CLASSIC
            else -> null
        }
        val conflict = (hardware.touch && hardware.classicImu) ||
            (factory != null && live != null && factory != live)
        return Result(chip, if (conflict) null else live ?: factory, prefix,
            "GT911: ${if (hardware.touch) "confirmed" else "not confirmed"}; QMI8658: ${if (hardware.classicImu) "confirmed" else "not confirmed"}", conflict)
    }
}
