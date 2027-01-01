package com.xteink.flasher.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.os.Build
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

class UsbSerialManager(private val context: Context) {

    companion object {
        private const val ACTION_USB_PERMISSION = "com.xteink.flasher.USB_PERMISSION"
        // ESP32-C3 and ESP32-S3 USB-Serial/JTAG VID:PID
        private const val ESP_USB_SERIAL_VID = 0x303A
        private const val ESP_USB_SERIAL_PID = 0x1001
    }

    private val usbManager: UsbManager =
        context.getSystemService(Context.USB_SERVICE) as UsbManager

    fun getAllDevices(): List<UsbDevice> = usbManager.deviceList.values.toList()

    fun getCdcDevices(): List<UsbDevice> =
        getAllDevices().filter { isCdcAcmDevice(it) }

    fun isCdcAcmDevice(device: UsbDevice): Boolean = device.serialPort() != null

    fun isEspUsbSerial(device: UsbDevice): Boolean {
        return device.vendorId == ESP_USB_SERIAL_VID && device.productId == ESP_USB_SERIAL_PID
    }

    fun hasPermission(device: UsbDevice): Boolean {
        return usbManager.hasPermission(device)
    }

    fun requestPermission(device: UsbDevice): Boolean {
        if (usbManager.hasPermission(device)) return true
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE
        } else {
            0
        }
        val permissionIntent = PendingIntent.getBroadcast(
            context, device.deviceId, Intent(ACTION_USB_PERMISSION).setPackage(context.packageName), flags
        )
        usbManager.requestPermission(device, permissionIntent)
        return false
    }

    suspend fun requestPermissionAsync(device: UsbDevice): Boolean {
        if (usbManager.hasPermission(device)) return true

        return suspendCancellableCoroutine { cont ->
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context, intent: Intent) {
                    if (intent.action == ACTION_USB_PERMISSION) {
                        val dev = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                        } else {
                            @Suppress("DEPRECATION")
                            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
                        }
                        val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                        if (dev?.deviceName == device.deviceName) {
                            try { context.unregisterReceiver(this) } catch (_: IllegalArgumentException) {}
                            if (cont.isActive) cont.resume(granted && hasPermission(device))
                        }
                    }
                }
            }

            val filter = IntentFilter(ACTION_USB_PERMISSION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(receiver, filter)
            }

            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_MUTABLE
            } else {
                0
            }
            val permissionIntent = PendingIntent.getBroadcast(
                context, device.deviceId, Intent(ACTION_USB_PERMISSION).setPackage(context.packageName), flags
            )
            cont.invokeOnCancellation {
                try { context.unregisterReceiver(receiver) } catch (_: Exception) {}
            }
            try {
                usbManager.requestPermission(device, permissionIntent)
            } catch (_: Exception) {
                try { context.unregisterReceiver(receiver) } catch (_: Exception) {}
                if (cont.isActive) cont.resume(false)
            }
        }
    }

    /** Refuse ambiguous reconnections rather than attaching to a different reader. */
    fun waitForReenumeration(previous: CdcAcmDevice.DeviceInfo): Pair<UsbDevice, UsbDeviceConnection>? {
        var deadline = android.os.SystemClock.elapsedRealtime() + 8000L
        Thread.sleep(700)
        val permissionRequested = mutableSetOf<String>()
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            val candidates = getCdcDevices().filter {
                it.vendorId == previous.vendorId && it.productId == previous.productId
            }
            if (candidates.size > 1) throw IllegalStateException("Multiple matching USB serial ports; connect only one reader")
            val candidate = candidates.singleOrNull()
            if (candidate != null) {
                if (!hasPermission(candidate)) {
                    if (permissionRequested.add(candidate.deviceName)) {
                        deadline = maxOf(deadline, android.os.SystemClock.elapsedRealtime() + 60_000L)
                        requestPermission(candidate)
                    }
                } else {
                    val serial = try { candidate.serialNumber } catch (_: Exception) { null }
                    if (!UsbPortPolicy.serialCompatible(previous.serialNumber, serial)) throw IllegalStateException("USB serial identity changed; disconnect and select the reader again")
                    openDevice(candidate)?.let { return candidate to it }
                }
            }
            Thread.sleep(200)
        }
        val inventory = getAllDevices().joinToString("; ") { dev ->
            val classes = (0 until dev.interfaceCount).joinToString(",") { dev.getInterface(it).interfaceClass.toString(16) }
            "%04X:%04X interfaces=%s permission=%s".format(dev.vendorId, dev.productId, classes, hasPermission(dev))
        }.ifEmpty { "none" }
        throw IllegalStateException("No matching USB serial port. Android USB inventory: $inventory. Restart reader with Power or exit USB Drive mode, then retry.")
    }

    fun openDevice(device: UsbDevice): UsbDeviceConnection? {
        return usbManager.openDevice(device)
    }
}
