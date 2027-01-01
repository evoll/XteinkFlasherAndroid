package com.xteink.flasher.usb

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface

class CdcAcmDevice(
    private var device: UsbDevice,
    private var connection: UsbDeviceConnection
) {
    companion object {
        private const val USB_RT_ACM = 0x21  // OUT | CLASS | INTERFACE
        private const val SET_CONTROL_LINE_STATE = 0x22
        private const val SET_LINE_CODING = 0x20
        private const val WRITE_TIMEOUT_MS = 10000
        private const val READ_TIMEOUT_MS = 5000
        private const val READ_BUFFER_SIZE = 4096
        private const val CONTROL_TIMEOUT_MS = 5000
    }

    private var controlInterface: UsbInterface? = null
    private var controlIndex: Int = 0
    private var controlClaimed = false
    private var dataInterface: UsbInterface? = null
    private var bulkInEndpoint: UsbEndpoint? = null
    private var bulkOutEndpoint: UsbEndpoint? = null
    private var claimed = false
    // State is scoped to the currently claimed connection; ROM chip is re-read before every write.
    var romSessionReady = false
        internal set
    private var knownSerial: String? = null
    private var mDtr = false
    private var mRts = false

    data class DeviceInfo(
        val deviceName: String,
        val vendorId: Int,
        val productId: Int,
        val manufacturerName: String?,
        val productName: String?,
        val serialNumber: String?
    )

    fun getDeviceInfo(): DeviceInfo {
        // Android may refuse descriptor reads when the old device has already detached.
        val currentSerial = try { device.serialNumber } catch (_: Exception) { null }
        if (!currentSerial.isNullOrBlank()) knownSerial = currentSerial
        return DeviceInfo(
            deviceName = device.deviceName,
            vendorId = device.vendorId,
            productId = device.productId,
            manufacturerName = try { device.manufacturerName } catch (_: Exception) { null },
            productName = try { device.productName } catch (_: Exception) { null },
            serialNumber = knownSerial
        )
    }

    fun open(): Boolean {
        if (claimed) return true
        val port = device.serialPort() ?: return false
        controlInterface = port.control?.let { device.getInterface(it) }
        controlIndex = controlInterface?.id ?: 0
        for (index in port.data) {
            val iface = device.getInterface(index)
            val endpoints = (0 until iface.endpointCount).map { iface.getEndpoint(it) }
                .filter { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK }
            val inEp = endpoints.firstOrNull { it.direction == UsbConstants.USB_DIR_IN }
            val outEp = endpoints.firstOrNull { it.direction == UsbConstants.USB_DIR_OUT }
            if (inEp != null && outEp != null && connection.claimInterface(iface, true)) {
                dataInterface = iface
                bulkInEndpoint = inEp
                bulkOutEndpoint = outEp
                claimed = true
                // Control transfers address the CDC control interface, not the data interface.
                controlClaimed = controlInterface?.takeIf { it.id != iface.id }
                    ?.let { connection.claimInterface(it, true) } == true
                getDeviceInfo() // cache identity while permission and enumeration are current
                return true
            }
        }
        return false
    }

    fun write(data: ByteArray, timeout: Int = WRITE_TIMEOUT_MS): Boolean {
        val ep = bulkOutEndpoint ?: return false
        val transferred = connection.bulkTransfer(ep, data, data.size, timeout)
        return transferred == data.size
    }

    fun read(timeout: Int = READ_TIMEOUT_MS): ByteArray? {
        val ep = bulkInEndpoint ?: return null
        val buffer = ByteArray(READ_BUFFER_SIZE)
        val received = connection.bulkTransfer(ep, buffer, buffer.size, timeout)
        return if (received > 0) {
            buffer.copyOf(received)
        } else {
            null
        }
    }

    fun clearInputBuffer() {
        val ep = bulkInEndpoint ?: return
        val buffer = ByteArray(READ_BUFFER_SIZE)
        // Drain any pending data
        // A running firmware can continuously emit logs; never drain indefinitely.
        val deadline = android.os.SystemClock.elapsedRealtime() + 500
        while (android.os.SystemClock.elapsedRealtime() < deadline &&
            connection.bulkTransfer(ep, buffer, buffer.size, 50) > 0) { /* drain */ }
    }

    /**
     * Set DTR and RTS control lines via CDC ACM SET_CONTROL_LINE_STATE.
     * Native USB Serial/JTAG interprets these control lines internally.
     */
    fun setDtrRts(dtr: Boolean, rts: Boolean): Boolean {
        mDtr = dtr
        mRts = rts
        val value = (if (mDtr) 0x1 else 0) or (if (mRts) 0x2 else 0)
        return connection.controlTransfer(
            USB_RT_ACM,
            SET_CONTROL_LINE_STATE,
            value,
            controlIndex,
            null, 0,
            CONTROL_TIMEOUT_MS
        ) >= 0
    }

    fun setLineCoding(baud: Int) {
        val data = ByteArray(7)
        data[0] = (baud and 0xFF).toByte()
        data[1] = ((baud ushr 8) and 0xFF).toByte()
        data[2] = ((baud ushr 16) and 0xFF).toByte()
        data[3] = ((baud ushr 24) and 0xFF).toByte()
        data[4] = 0 // 1 stop bit
        data[5] = 0 // no parity
        data[6] = 8 // 8 data bits

        connection.controlTransfer(
            USB_RT_ACM,
            SET_LINE_CODING,
            0,
            controlIndex,
            data,
            data.size,
            CONTROL_TIMEOUT_MS
        )
    }

    /**
     * Programmatically enter ESP32-C3/S3 ROM bootloader via the native
     * USB Serial/JTAG CDC control-line sequence used by esptool-js.
     * No physical button press is required when USB Serial/JTAG download
     * mode is not disabled and the running firmware keeps USB alive.
     *
     * This is different from the classic USB-UART bridge sequence where
     * DTR/RTS are physically wired to GPIO9 and EN.
     */
    fun enterBootloader(): Boolean {
        romSessionReady = false
        val acknowledged = UsbResetSequence.enter(::setDtrRts, Thread::sleep)
        clearInputBuffer()
        return acknowledged
    }

    /**
     * Reset the device via RTS line (without entering bootloader).
     */
    fun resetDevice(holdMs: Long = 500): Boolean {
        romSessionReady = false
        return UsbResetSequence.reset(::setDtrRts, Thread::sleep, holdMs)
    }

    /**
     * Close the current USB connection without destroying the CdcAcmDevice.
     * Call this before USB re-enumeration (e.g., after enterBootloader triggers a reset).
     */
    fun closeConnection() {
        romSessionReady = false
        if (controlClaimed) {
            try { controlInterface?.let { connection.releaseInterface(it) } } catch (_: Exception) {}
            controlClaimed = false
        }
        if (claimed) {
            try { dataInterface?.let { connection.releaseInterface(it) } } catch (_: Exception) {}
            claimed = false
        }
        try { connection.close() } catch (_: Exception) {}
        dataInterface = null
        controlInterface = null
        bulkInEndpoint = null
        bulkOutEndpoint = null
    }

    /**
     * Reconnect with a new UsbDevice and UsbDeviceConnection after USB re-enumeration.
     * Updates all internal references and re-claims the interface.
     * @return true if reconnection succeeded
     */
    fun reconnect(newDevice: UsbDevice, newConnection: UsbDeviceConnection): Boolean {
        closeConnection()
        device = newDevice
        connection = newConnection
        mDtr = false
        mRts = false
        return open()
    }

    fun close() = closeConnection()

    fun isOpen(): Boolean = claimed
}
