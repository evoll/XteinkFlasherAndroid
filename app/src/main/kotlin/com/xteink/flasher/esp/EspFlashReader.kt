package com.xteink.flasher.esp

/**
 * Reads data from ESP32 flash using ROM bootloader SPI_READ command.
 * Note: This is the slow ROM read (~90 kbit/s), not the stub streaming read.
 */
class EspFlashReader(private val executor: EspCommandExecutor) {

    companion object {
        // ROM SPI_READ can handle up to 64 bytes per call
        const val READ_CHUNK_SIZE = 64
    }

    /**
     * Read flash data at the given address.
     * @param address Flash offset to start reading
     * @param size Number of bytes to read
     * @param progressCallback Called periodically with (bytesRead, totalBytes)
     * @return Read data
     */
    fun readFlash(
        address: Int,
        size: Int,
        progressCallback: ((read: Int, total: Int) -> Unit)? = null
    ): ByteArray {
        require(address >= 0 && size > 0 && address.toLong() + size <= com.xteink.flasher.flash.FlashConfig.FLASH_SIZE) { "Read exceeds flash boundary" }
        val result = ByteArray(size)
        var offset = 0

        while (offset < size) {
            val chunkSize = minOf(READ_CHUNK_SIZE, size - offset)

            val response = try { executor.executeCommand(
                EspCommand.CMD_SPI_READ,
                EspCommand.buildSpiReadPayload(address + offset, chunkSize),
                timeoutMs = EspCommand.TIMEOUT_SPI_READ,
                responseDataLength = READ_CHUNK_SIZE
            ) } catch (e: EspCommandExecutor.EspException) {
                throw EspCommandExecutor.EspException("SPI_READ at 0x${(address + offset).toString(16)}: ${e.message}")
            }

            if (!response.success) {
                throw EspCommandExecutor.EspException(
                    "SPI_READ failed at offset 0x${(address + offset).toUInt().toString(16).uppercase()}: error ${response.errorCode}"
                )
            }

            require(response.payload.size == READ_CHUNK_SIZE + 4) { "Malformed ROM SPI_READ response" }
            val dataPayload = response.payload.copyOfRange(0, READ_CHUNK_SIZE)

            val copyLen = minOf(dataPayload.size, chunkSize)
            if (copyLen > 0) {
                System.arraycopy(dataPayload, 0, result, offset, copyLen)
            }
            offset += copyLen

            progressCallback?.invoke(offset, size)
        }

        return result
    }
}
