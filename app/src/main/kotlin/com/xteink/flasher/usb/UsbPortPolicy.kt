package com.xteink.flasher.usb

/** Descriptor-only selection, shared by discovery and interface claiming. */
internal object UsbPortPolicy {
    data class Interface(val index: Int, val type: Int, val subclass: Int, val bulkIn: Boolean, val bulkOut: Boolean)
    data class Port(val control: Int?, val data: List<Int>)

    fun select(native: Boolean, interfaces: List<Interface>): Port? {
        val control = interfaces.firstOrNull { it.type == 2 && it.subclass == 2 }
            ?: interfaces.firstOrNull { it.type == 2 }
        val cdc = interfaces.filter { it.type == 10 && it.bulkIn && it.bulkOut }
        if (cdc.isNotEmpty() && (native || control != null)) {
            return Port(control?.index, cdc.map { it.index })
        }
        // Legacy native descriptor fallback. Never prefer it over standard CDC data,
        // select MSC, or pick between multiple vendor-specific bulk interfaces.
        if (native && control != null && interfaces.none { it.type == 8 }) {
            val vendor = interfaces.filter { it.type == 255 && it.bulkIn && it.bulkOut }.singleOrNull()
            if (vendor != null) return Port(control.index, listOf(vendor.index))
        }
        return null
    }

    fun serialCompatible(previous: String?, current: String?): Boolean =
        previous.isNullOrBlank() || current.isNullOrBlank() || previous == current
}
