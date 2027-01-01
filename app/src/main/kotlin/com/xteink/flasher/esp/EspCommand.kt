package com.xteink.flasher.esp

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * ESP32 ROM bootloader command definitions and packet building/parsing.
 */
object EspCommand {

    // Command IDs
    const val CMD_FLASH_BEGIN: Byte = 0x02
    const val CMD_FLASH_DATA: Byte = 0x03
    const val CMD_FLASH_END: Byte = 0x04
    const val CMD_MEM_BEGIN: Byte = 0x05
    const val CMD_MEM_END: Byte = 0x06
    const val CMD_MEM_DATA: Byte = 0x07
    const val CMD_SYNC: Byte = 0x08
    const val CMD_WRITE_REG: Byte = 0x09
    const val CMD_READ_REG: Byte = 0x0A
    const val CMD_SPI_SET_PARAMS: Byte = 0x0B
    const val CMD_SPI_ATTACH: Byte = 0x0D
    const val CMD_SPI_READ: Byte = 0x0E
    const val CMD_CHANGE_BAUD: Byte = 0x0F
    const val CMD_SPI_FLASH_MD5: Byte = 0x13
    const val CMD_GET_SECURITY_INFO: Byte = 0x14

    // SYNC pattern: 0x07 0x07 0x12 0x20 + 32x 0x55
    val SYNC_PATTERN: ByteArray = byteArrayOf(
        0x07, 0x07, 0x12, 0x20,
        0x55, 0x55, 0x55, 0x55, 0x55, 0x55, 0x55, 0x55,
        0x55, 0x55, 0x55, 0x55, 0x55, 0x55, 0x55, 0x55,
        0x55, 0x55, 0x55, 0x55, 0x55, 0x55, 0x55, 0x55,
        0x55, 0x55, 0x55, 0x55, 0x55, 0x55, 0x55, 0x55
    )

    // Chip detection register
    const val CHIP_DETECT_MAGIC_REG: Int = 0x40001000.toInt()

    // Direction bytes
    const val DIR_REQUEST: Byte = 0x00
    const val DIR_RESPONSE: Byte = 0x01

    // Checksum init value
    const val CHECKSUM_INIT: Byte = 0xEF.toByte()

    // Response error codes (ROM bootloader)
    const val ERR_INVALID: Int = 0x05
    const val ERR_FAILED: Int = 0x06
    const val ERR_INVALID_CRC: Int = 0x07
    const val ERR_WRITE_ERROR: Int = 0x08
    const val ERR_READ_ERROR: Int = 0x09
    const val ERR_READ_LENGTH_ERROR: Int = 0x0A
    const val ERR_DEFLATE_ERROR: Int = 0x0B

    // Command timeouts (ms)
    const val TIMEOUT_SYNC: Int = 200        // per attempt, retried during bootloader entry
    const val TIMEOUT_FLASH_BEGIN: Int = 120_000
    const val TIMEOUT_FLASH_DATA: Int = 60_000
    const val TIMEOUT_FLASH_END: Int = 30_000
    const val TIMEOUT_DEFAULT: Int = 10_000
    const val TIMEOUT_SPI_READ: Int = 30_000

    data class Request(
        val command: Byte,
        val payload: ByteArray,
        val checksumRequired: Boolean = false
    ) {
        val checksum: Int get() {
            if (!checksumRequired) return 0
            var cs = CHECKSUM_INIT.toInt() and 0xFF
            for (i in 16 until payload.size) {
                cs = cs xor (payload[i].toInt() and 0xFF)
            }
            return cs
        }

        fun toBytes(): ByteArray {
            val cs = checksum
            val buffer = ByteBuffer.allocate(8 + payload.size)
            buffer.order(ByteOrder.LITTLE_ENDIAN)
            buffer.put(DIR_REQUEST)
            buffer.put(command)
            buffer.putShort(payload.size.toShort())
            buffer.putInt(cs)
            buffer.put(payload)
            return buffer.array()
        }
    }

    data class Response(
        val command: Byte,
        val size: Int,
        val value: Long,
        val payload: ByteArray,
        val success: Boolean,
        val errorCode: Int
    )

    fun getTimeout(command: Byte): Int = when (command) {
        CMD_FLASH_BEGIN -> TIMEOUT_FLASH_BEGIN
        CMD_FLASH_DATA -> TIMEOUT_FLASH_DATA
        CMD_FLASH_END -> TIMEOUT_FLASH_END
        CMD_SPI_READ -> TIMEOUT_SPI_READ
        else -> TIMEOUT_DEFAULT
    }

    fun parseResponse(data: ByteArray, responseDataLength: Int = 0): Response? {
        if (data.size < 8) return null
        try {
            val buf = ByteBuffer.wrap(data)
            buf.order(ByteOrder.LITTLE_ENDIAN)
            val direction = buf.get()
            val command = buf.get()
            val size = buf.short.toInt() and 0xFFFF
            val value = buf.int.toLong() and 0xFFFFFFFFL

            if (direction != DIR_RESPONSE || size != data.size - 8) return null
            val payload = if (data.size > 8) data.copyOfRange(8, data.size) else ByteArray(0)

            // Status is the first two bytes after the expected response data.
            // ROMs may append two reserved bytes after it.
            var success = false
            var errorCode = 0
            if (payload.size >= responseDataLength + 2) {
                val status = payload[responseDataLength].toInt() and 0xFF
                errorCode = payload[responseDataLength + 1].toInt() and 0xFF
                success = status == 0
            }

            return Response(command, size, value, payload, success, errorCode)
        } catch (e: Exception) {
            return null
        }
    }

    // --- Payload builders ---

    fun buildSyncPayload(): ByteArray = SYNC_PATTERN

    fun buildFlashBeginPayload(
        eraseSize: Int,
        blocks: Int,
        blockSize: Int,
        offset: Int,
        encryptedWrite: Boolean = false
    ): ByteArray {
        val buf = ByteBuffer.allocate(20)
        buf.order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(eraseSize)
        buf.putInt(blocks)
        buf.putInt(blockSize)
        buf.putInt(offset)
        buf.putInt(if (encryptedWrite) 1 else 0)
        return buf.array()
    }

    fun buildFlashDataPayload(blockData: ByteArray, seq: Int): ByteArray {
        val buf = ByteBuffer.allocate(16 + blockData.size)
        buf.order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(blockData.size)
        buf.putInt(seq)
        buf.putInt(0)
        buf.putInt(0)
        buf.put(blockData)
        return buf.array()
    }

    fun buildFlashEndPayload(execute: Int): ByteArray {
        val buf = ByteBuffer.allocate(4)
        buf.order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(execute)
        return buf.array()
    }

    fun buildMemBeginPayload(size: Int, blocks: Int, blockSize: Int, offset: Int): ByteArray {
        val buf = ByteBuffer.allocate(16)
        buf.order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(size)
        buf.putInt(blocks)
        buf.putInt(blockSize)
        buf.putInt(offset)
        return buf.array()
    }

    fun buildMemDataPayload(blockData: ByteArray, seq: Int): ByteArray {
        val buf = ByteBuffer.allocate(16 + blockData.size)
        buf.order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(blockData.size)
        buf.putInt(seq)
        buf.putInt(0)
        buf.putInt(0)
        buf.put(blockData)
        return buf.array()
    }

    fun buildMemEndPayload(entryPoint: Int): ByteArray {
        val buf = ByteBuffer.allocate(8)
        buf.order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(if (entryPoint == 0) 1 else 0)
        buf.putInt(entryPoint)
        return buf.array()
    }

    fun buildReadRegPayload(address: Int): ByteArray {
        val buf = ByteBuffer.allocate(4)
        buf.order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(address)
        return buf.array()
    }

    fun buildSpiSetParamsPayload(
        totalSize: Int, blockSize: Int, sectorSize: Int, pageSize: Int, statusMask: Int
    ): ByteArray {
        val buf = ByteBuffer.allocate(24)
        buf.order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(0) // id
        buf.putInt(totalSize)
        buf.putInt(blockSize)
        buf.putInt(sectorSize)
        buf.putInt(pageSize)
        buf.putInt(statusMask)
        return buf.array()
    }

    fun buildSpiAttachPayload(): ByteArray {
        val buf = ByteBuffer.allocate(8)
        buf.order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(0) // hspi
        buf.putInt(0) // reserved
        return buf.array()
    }

    fun buildSpiReadPayload(address: Int, size: Int): ByteArray {
        val buf = ByteBuffer.allocate(8)
        buf.order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(address)
        buf.putInt(size)
        return buf.array()
    }

    fun buildFlashMd5Payload(address: Int, size: Int): ByteArray =
        ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).putInt(address).putInt(size)
            .putInt(0).putInt(0).array()

    fun buildChangeBaudPayload(baud: Int): ByteArray {
        val buf = ByteBuffer.allocate(8)
        buf.order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(baud)
        buf.putInt(0)
        return buf.array()
    }
}
