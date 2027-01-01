package com.xteink.flasher.usb

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice

internal fun UsbDevice.serialPort(): UsbPortPolicy.Port? {
    val interfaces = (0 until interfaceCount).map { index ->
        val iface = getInterface(index)
        val endpoints = (0 until iface.endpointCount).map { iface.getEndpoint(it) }
            .filter { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK }
        UsbPortPolicy.Interface(index, iface.interfaceClass, iface.interfaceSubclass,
            endpoints.any { it.direction == UsbConstants.USB_DIR_IN },
            endpoints.any { it.direction == UsbConstants.USB_DIR_OUT })
    }
    return UsbPortPolicy.select(vendorId == 0x303A && productId == 0x1001, interfaces)
}
