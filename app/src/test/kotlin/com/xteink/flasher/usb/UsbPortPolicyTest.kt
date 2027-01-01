package com.xteink.flasher.usb

import org.junit.Assert.*
import org.junit.Test

class UsbPortPolicyTest {
    private fun iface(index: Int, type: Int, subclass: Int = 0, bulk: Boolean = false) =
        UsbPortPolicy.Interface(index, type, subclass, bulk, bulk)

    @Test fun standardNativePrefersCdcOverJtagRegardlessOfOrder() {
        val port = UsbPortPolicy.select(true, listOf(iface(0, 255, bulk = true), iface(1, 2, 2), iface(2, 10, bulk = true)))!!
        assertEquals(1, port.control)
        assertEquals(listOf(2), port.data)
    }

    @Test fun legacyControlSubclassAndGenericCdcAreAccepted() {
        val interfaces = listOf(iface(0, 2, 0), iface(1, 10, bulk = true))
        assertEquals(listOf(1), UsbPortPolicy.select(true, interfaces)!!.data)
        assertEquals(listOf(1), UsbPortPolicy.select(false, interfaces)!!.data)
    }

    @Test fun nativeDataOnlyAndUnambiguousLegacyVendorFallbackAreAccepted() {
        assertEquals(listOf(0), UsbPortPolicy.select(true, listOf(iface(0, 10, bulk = true)))!!.data)
        val interfaces = listOf(iface(0, 2), iface(1, 255, bulk = true))
        assertEquals(listOf(1), UsbPortPolicy.select(true, interfaces)!!.data)
        assertNull(UsbPortPolicy.select(false, interfaces))
        assertNull(UsbPortPolicy.select(true, interfaces + iface(2, 255, bulk = true)))
    }

    @Test fun storageJtagOnlyAndIncompleteSerialAreRejected() {
        assertNull(UsbPortPolicy.select(true, listOf(iface(0, 8, bulk = true))))
        assertNull(UsbPortPolicy.select(true, listOf(iface(0, 255, bulk = true))))
        assertNull(UsbPortPolicy.select(true, listOf(iface(0, 2), iface(1, 10))))
        assertNull(UsbPortPolicy.select(true, listOf(iface(0, 2), iface(1, 255, bulk = true), iface(2, 8, bulk = true))))
    }

    @Test fun serialMustMatchWhenBothAreAvailable() {
        assertTrue(UsbPortPolicy.serialCompatible("abc", "abc"))
        assertTrue(UsbPortPolicy.serialCompatible(null, "abc"))
        assertTrue(UsbPortPolicy.serialCompatible("abc", null))
        assertFalse(UsbPortPolicy.serialCompatible("abc", "xyz"))
    }
}
