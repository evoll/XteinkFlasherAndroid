package com.xteink.flasher.esp

/**
 * Writes data to ESP32 flash using ROM bootloader FLASH_BEGIN/DATA/END commands.
 * Block size: 1024 bytes (ROM bootloader default).
 */
class EspFlashWriter(private val executor: EspCommandExecutor) {

    companion object {
        const val ROM_BLOCK_SIZE = 0x400
        const val STUB_BLOCK_SIZE = 0x4000
    }

    var blockSize: Int = ROM_BLOCK_SIZE

    /**
     * Write data to flash at the given address.
     * @param address Flash offset
     * @param data Data to write
     * @param progressCallback Called after each block with (bytesWritten, totalBytes)
     */
    fun writeFlash(
        address: Int,
        data: ByteArray,
        progressCallback: ((written: Int, total: Int) -> Unit)? = null
    ) {
        val size = data.size
        require(address >= 0 && address % 4096 == 0 && size > 0) { "Invalid write address/size" }
        val blocks = (size + blockSize - 1) / blockSize
        require(address.toLong() + blocks.toLong() * blockSize <= com.xteink.flasher.flash.FlashConfig.FLASH_SIZE) { "Write exceeds flash boundary" }

        // FLASH_BEGIN
        val beginResponse = executor.executeCommand(
            EspCommand.CMD_FLASH_BEGIN,
            EspCommand.buildFlashBeginPayload(size, blocks, blockSize, address),
            // Same erase timeout scaling as esptool (30 seconds/MiB).
            timeoutMs = maxOf(120_000, ((size.toLong() * 30_000 + 0xFFFFF) / 0x100000).toInt())
        )
        if (!beginResponse.success) {
            throw EspCommandExecutor.EspException(
                "FLASH_BEGIN failed at 0x${address.toUInt().toString(16).uppercase()}: error ${beginResponse.errorCode}"
            )
        }

        // Send data blocks
        for (i in 0 until blocks) {
            val offset = i * blockSize
            val remaining = size - offset
            val blockLen = minOf(blockSize, remaining)

            // Create block, padding with 0xFF if needed
            val block = ByteArray(blockSize) { 0xFF.toByte() }
            System.arraycopy(data, offset, block, 0, blockLen)

            val dataResponse = executor.executeCommand(
                EspCommand.CMD_FLASH_DATA,
                EspCommand.buildFlashDataPayload(block, i),
                checksum = true
            )
            if (!dataResponse.success) {
                throw EspCommandExecutor.EspException(
                    "FLASH_DATA failed at block $i: error ${dataResponse.errorCode}"
                )
            }

            val written = minOf((i + 1) * blockSize, size)
            progressCallback?.invoke(written, size)
        }
    }

    /**
     * Finalize flash and optionally reboot the device.
     * @param reboot true to reboot (execute=0 means reboot, confusingly)
     */
    fun flashEnd(reboot: Boolean = true): Boolean {
        val execute = if (reboot) 0 else 1
        val response = try {
            executor.executeCommand(
                EspCommand.CMD_FLASH_END,
                EspCommand.buildFlashEndPayload(execute)
            )
        } catch (e: EspCommandExecutor.EspException) {
            if (!reboot) throw e
            // USB may detach before the response, but this is not a confirmed reset.
            return false
        }
        if (!response.success) {
            throw EspCommandExecutor.EspException("FLASH_END failed: error ${response.errorCode}")
        }
        return true
    }
}
