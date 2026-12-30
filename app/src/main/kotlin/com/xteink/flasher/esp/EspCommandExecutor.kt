package com.xteink.flasher.esp

import com.xteink.flasher.usb.CdcAcmDevice

/**
 * Sends ESP bootloader commands over CDC ACM USB and receives responses.
 * Handles SLIP framing, timeouts, and response verification.
 */
class EspCommandExecutor(private val device: CdcAcmDevice) {

    class EspException(message: String) : Exception(message)

    private val frames = SlipFrameBuffer()

    fun clearInput() {
        frames.clear()
        device.clearInputBuffer()
    }

    /**
     * Send a command and wait for a matching response.
     * @param command Command ID
     * @param payload Payload bytes
     * @param checksum Whether to compute XOR checksum
     * @param timeoutMs Response timeout in milliseconds
     * @return Parsed response
     */
    fun executeCommand(
        command: Byte,
        payload: ByteArray,
        checksum: Boolean = false,
        timeoutMs: Int = EspCommand.getTimeout(command),
        responseDataLength: Int = 0,
        clearInput: Boolean = false
    ): EspCommand.Response {
        val request = EspCommand.Request(command, payload, checksum)
        val frame = request.toBytes()
        val encoded = SlipCodec.encode(frame)

        if (clearInput) {
            clearInput()
        }

        // Send the SLIP-encoded frame
        if (!device.write(encoded, timeout = if (command == EspCommand.CMD_SYNC) timeoutMs else 10000)) {
            throw EspException("USB write failed for command 0x${command.toUByte().toString(16).uppercase()}")
        }

        // Skip stale command echoes and malformed frames until the same deadline.
        val deadline = System.nanoTime() + timeoutMs.toLong() * 1_000_000L
        while (true) {
            val remaining = (deadline - System.nanoTime()) / 1_000_000L
            if (remaining <= 0) break
            val responseBytes = readSlipFrameWithTimeout(remaining.toInt()) ?: break
            val decoded = try { SlipCodec.decode(responseBytes) } catch (_: IllegalArgumentException) { continue }
            val response = EspCommand.parseResponse(decoded, responseDataLength) ?: continue
            if (response.command == command) return response
        }
        throw EspException("Timeout waiting for matching response to command 0x${command.toUByte().toString(16).uppercase()}")
    }

    fun sendCommand(
        command: Byte,
        payload: ByteArray,
        checksum: Boolean = false
    ) {
        val request = EspCommand.Request(command, payload, checksum)
        val frame = request.toBytes()
        val encoded = SlipCodec.encode(frame)
        if (!device.write(encoded)) {
            throw EspException("USB write failed for command 0x${command.toUByte().toString(16).uppercase()}")
        }
    }

    /**
     * Try to sync with the bootloader. Retries up to [maxRetries] times.
     * @return true if sync succeeded
     */
    fun trySync(maxRetries: Int = 100, checkCancelled: () -> Unit = {}): Boolean {
        val payload = EspCommand.buildSyncPayload()
        clearInput()
        for (attempt in 0 until maxRetries) {
            checkCancelled()
            try {
                val response = executeCommand(
                    EspCommand.CMD_SYNC,
                    payload,
                    checksum = false,
                    timeoutMs = EspCommand.TIMEOUT_SYNC
                )
                if (response.success) {
                    Thread.sleep(50)
                    clearInput()
                    return true
                }
            } catch (_: Exception) {
                // Retry
                Thread.sleep(10)
            }
        }
        return false
    }

    /**
     * Read a complete SLIP frame from USB with timeout.
     * Accumulates bytes until a complete frame (between delimiters) is received.
     */
    fun readRawFrameWithTimeout(timeoutMs: Int): ByteArray? {
        val deadline = System.nanoTime() + timeoutMs.toLong() * 1_000_000L
        while (true) {
            val remaining = (deadline - System.nanoTime()) / 1_000_000L
            if (remaining <= 0) return null
            val frame = readSlipFrameWithTimeout(remaining.toInt()) ?: return null
            try { return SlipCodec.decode(frame) } catch (_: IllegalArgumentException) { }
        }
    }

    private fun readSlipFrameWithTimeout(timeoutMs: Int): ByteArray? {
        val deadline = System.nanoTime() + timeoutMs.toLong() * 1_000_000L
        while (true) {
            frames.poll()?.let { return it }
            val remaining = (deadline - System.nanoTime()) / 1_000_000L
            if (remaining <= 0) return null
            val chunk = device.read(timeout = minOf(500, remaining.toInt()))
            if (chunk != null && chunk.isNotEmpty()) frames.feed(chunk)
        }
    }
}
