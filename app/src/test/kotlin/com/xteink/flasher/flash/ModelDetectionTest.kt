package com.xteink.flasher.flash

import org.junit.Assert.*
import org.junit.Test

class ModelDetectionTest {
    private fun word(value: String): Long = value.toByteArray(Charsets.US_ASCII)
        .foldIndexed(0L) { i, acc, byte -> acc or ((byte.toLong() and 0xFF) shl (i * 8)) }

    @Test fun documentedClassic() {
        val prefix = ModelDetection.decodeS3Prefix(word("X4BB"), word("02CN"))
        assertEquals("X4BB02CN", prefix)
        assertEquals(FlashProfile.X4_CLASSIC, ModelDetection.classify(EspChip.S3, prefix).profile)
    }

    @Test fun documentedProRegions() {
        for (region in listOf("02CN", "02EN")) {
            val prefix = ModelDetection.decodeS3Prefix(word("X4CB"), word(region))
            assertEquals(FlashProfile.X4_PRO, ModelDetection.classify(EspChip.S3, prefix).profile)
        }
    }

    @Test fun unknownAndErasedNeedManualSelection() {
        assertNull(ModelDetection.decodeS3Prefix(0, 0))
        assertNull(ModelDetection.decodeS3Prefix(0xFFFFFFFFL, 0xFFFFFFFFL))
        assertNull(ModelDetection.classify(EspChip.S3, "X4BB02EN").profile)
        assertNull(ModelDetection.classify(EspChip.S3, "X4ZZ02CN").profile)
        assertNull(ModelDetection.classify(EspChip.C3, "X4CB02EN").profile)
    }

    @Test fun c3TwoPassFingerprint() {
        fun classify(a: Int, b: Int) = ModelDetection.classify(EspChip.C3, null,
            ModelDetection.Hardware(c3Scores = a to b)).profile
        assertEquals(FlashProfile.X3, classify(2, 3))
        assertEquals(FlashProfile.X4, classify(0, 0))
        assertNull(classify(1, 0))
        assertNull(classify(3, 0))
    }

    @Test fun s3PositiveHardwareAndConflict() {
        assertEquals(FlashProfile.X4_PRO, ModelDetection.classify(EspChip.S3, null,
            ModelDetection.Hardware(touch = true)).profile)
        assertEquals(FlashProfile.X4_CLASSIC, ModelDetection.classify(EspChip.S3, null,
            ModelDetection.Hardware(classicImu = true)).profile)
        assertTrue(ModelDetection.classify(EspChip.S3, "X4BB02CN",
            ModelDetection.Hardware(touch = true)).conflict)
        assertTrue(ModelDetection.classify(EspChip.S3, null,
            ModelDetection.Hardware(touch = true, classicImu = true)).conflict)
        assertNull(ModelDetection.classify(EspChip.S3, null).profile)
    }
}
