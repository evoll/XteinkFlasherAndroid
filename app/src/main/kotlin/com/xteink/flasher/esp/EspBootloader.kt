package com.xteink.flasher.esp

import com.xteink.flasher.usb.CdcAcmDevice

/**
 * High-level ESP32-C3 / ESP32-S3 ROM bootloader operations.
 */
class EspBootloader(private val executor: EspCommandExecutor) {

    class BootloaderException(message: String) : Exception(message)

    /**
     * Sync with the ROM bootloader. Call CdcAcmDevice.enterBootloader() first
     * to enter bootloader mode via DTR/RTS.
     * @return true if synced successfully
     */
    fun sync(maxRetries: Int = 150, checkCancelled: () -> Unit = {}): Boolean {
        return executor.trySync(maxRetries = maxRetries, checkCancelled = checkCancelled)
    }

    /**
     * Read the chip detect magic register to identify the chip.
     * @return ROM chip identification register value
     */
    fun readChipMagic(): Long {
        val response = executor.executeCommand(
            EspCommand.CMD_READ_REG,
            EspCommand.buildReadRegPayload(EspCommand.CHIP_DETECT_MAGIC_REG)
        )
        if (!response.success) {
            throw BootloaderException("Failed to read chip detect register")
        }
        return response.value
    }

    /**
     * Read an arbitrary register.
     */
    fun readRegister(address: Int): Long {
        val response = executor.executeCommand(
            EspCommand.CMD_READ_REG,
            EspCommand.buildReadRegPayload(address)
        )
        if (!response.success) {
            throw BootloaderException("Failed to read register 0x${address.toUInt().toString(16).uppercase()}")
        }
        return response.value
    }

    /** Volatile MMIO only, used by the GPIO and SPI ID probes. Never call for eFuse registers. */
    fun writeRegister(address: Int, value: Int, mask: Int) {
        val payload = java.nio.ByteBuffer.allocate(16).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putInt(address).putInt(value).putInt(mask).putInt(0).array()
        val response = executor.executeCommand(EspCommand.CMD_WRITE_REG, payload, timeoutMs = 1000)
        if (!response.success) throw BootloaderException("Volatile register write failed")
    }

    /** esptool v4.8.1: USB Serial/JTAG core reset does not reset RTC watchdogs. */
    fun prepareS3UsbWatchdogs() {
        if (s3RomConsole() != 4) return
        writeRegister(0x600080B0, 0x50D83AA1, -1)
        try { writeRegister(0x60008098, 0, -1) }
        finally { writeRegister(0x600080B0, 0, -1) }
        writeRegister(0x600080B8, 0x8F1D312A.toInt(), -1)
        try { writeRegister(0x600080B4, Int.MIN_VALUE, Int.MIN_VALUE) }
        finally { writeRegister(0x600080B8, 0, -1) }
    }

    /** ROM console selector from esptool: 3=USB-OTG, 4=USB Serial/JTAG. */
    fun s3RomConsole(): Int = (readRegister(0x3FCEF14C) and 0xFF).toInt()

    /** Clear forced download mode while ROM is still responsive. */
    fun clearS3ForceDownload() {
        writeRegister(0x6000812C, 0, 1)
        if ((readRegister(0x6000812C) and 1L) != 0L)
            throw BootloaderException("USB force-download bit did not clear")
    }

    fun s3SpiBootStrapHigh(): Boolean = (readRegister(0x60004038) and 8L) != 0L

    /** Full watchdog reset, reserved for manual ROM entry (latched GPIO0 low). */
    fun watchdogResetS3(): Boolean {
        writeRegister(0x600080B0, 0x50D83AA1, -1)
        try {
            writeRegister(0x6000809C, 2000, -1)
        } catch (e: Exception) {
            try { writeRegister(0x600080B0, 0, -1) } catch (_: Exception) {}
            throw e
        }
        // Once the watchdog has been enabled the port may disappear before its
        // reply. Do not send further commands if the trigger is unacknowledged.
        val acknowledged = try {
            writeRegister(0x60008098, 0xD0000102.toInt(), -1)
            true
        } catch (_: EspCommandExecutor.EspException) { false }
        if (acknowledged) {
            try { writeRegister(0x600080B0, 0, -1) } catch (_: Exception) {}
        }
        Thread.sleep(1000)
        return acknowledged
    }

    /** Refuse raw operations on locked/encrypted or secure-boot devices. */
    fun requirePlainFlash(expectedChip: Int) {
        val response = executor.executeCommand(EspCommand.CMD_GET_SECURITY_INFO, ByteArray(0), responseDataLength = 20)
        if (!response.success || response.payload.size != 24)
            throw BootloaderException("Cannot verify chip security state")
        val data = java.nio.ByteBuffer.wrap(response.payload).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val flags = data.getInt(0)
        val cryptCount = response.payload[4].toInt() and 255
        val chipId = data.getInt(12)
        if (chipId != expectedChip || (flags and 5) != 0 || Integer.bitCount(cryptCount) % 2 != 0)
            throw BootloaderException("Raw flash operations unsupported on secured/encrypted devices or mismatched chip")
    }

    /** Read JEDEC ID using the same read-only SPI command/register map as esptool 4.8.1 C3/S3. */
    fun readFlashId(): Long {
        val base = 0x60002000
        val usr = base + 0x18
        val usr2 = base + 0x20
        val misoLen = base + 0x28
        val w0 = base + 0x58
        val saved = listOf(usr, usr2, misoLen, w0).associateWith { readRegister(it).toInt() }
        val commandBit = 1 shl 18
        try {
            writeRegister(misoLen, 23, -1)
            writeRegister(usr, (1 shl 31) or (1 shl 28), -1)
            writeRegister(usr2, (7 shl 28) or 0x9F, -1)
            writeRegister(w0, 0, -1)
            writeRegister(base, commandBit, -1)
            repeat(10) {
                if ((readRegister(base) and commandBit.toLong()) == 0L)
                    return readRegister(w0) and 0xFFFFFFL
            }
            throw BootloaderException("JEDEC read timed out")
        } finally {
            // A restore failure aborts connection rather than writing with changed SPI registers.
            saved.forEach { (address, value) -> writeRegister(address, value, -1) }
        }
    }

    /** ROM returns 32 ASCII hex characters plus four status/reserved bytes. */
    fun flashMd5(address: Int, size: Int): String {
        val response = executor.executeCommand(EspCommand.CMD_SPI_FLASH_MD5,
            EspCommand.buildFlashMd5Payload(address, size),
            timeoutMs = 180_000, responseDataLength = 32)
        if (!response.success || response.payload.size != 36) throw BootloaderException("Flash MD5 failed")
        val digest = String(response.payload.copyOfRange(0, 32), Charsets.US_ASCII)
        if (!digest.matches(Regex("[0-9a-fA-F]{32}"))) throw BootloaderException("Invalid flash MD5")
        return digest.lowercase(java.util.Locale.ROOT)
    }

    /**
     * Attach to SPI flash.
     */
    fun spiAttach() {
        val response = executor.executeCommand(
            EspCommand.CMD_SPI_ATTACH,
            EspCommand.buildSpiAttachPayload()
        )
        if (!response.success) {
            throw BootloaderException("SPI attach failed: error code ${response.errorCode}")
        }
    }

    /**
     * Configure SPI flash parameters for Xteink X4 (16MB flash).
     */
    fun spiSetParams16MB() {
        // totalSize=16MB, blockSize=64KB, sectorSize=4KB, pageSize=256, statusMask=0xFFFF
        val response = executor.executeCommand(
            EspCommand.CMD_SPI_SET_PARAMS,
            EspCommand.buildSpiSetParamsPayload(
                totalSize = 0x1000000,  // 16 MB
                blockSize = 0x10000,    // 64 KB
                sectorSize = 0x1000,    // 4 KB
                pageSize = 0x100,       // 256
                statusMask = 0xFFFF
            )
        )
        if (!response.success) {
            throw BootloaderException("SPI set params failed: error code ${response.errorCode}")
        }
    }

    /**
     * Change baud rate.
     */
    fun changeBaud(baud: Int) {
        val response = executor.executeCommand(
            EspCommand.CMD_CHANGE_BAUD,
            EspCommand.buildChangeBaudPayload(baud)
        )
        if (!response.success) {
            throw BootloaderException("Change baud rate failed")
        }
    }
}
