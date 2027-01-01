package com.xteink.flasher.flash

/** ROM-mediated open-drain I2C. Only documented Xteink board pins are used. */
internal class HardwareProbe(
    private val read: (Int) -> Long,
    private val write: (Int, Int, Int) -> Unit
) {
    private val gpio = 0x60004000
    private val mux = 0x60009000
    private data class Saved(val address: Int, val mask: Int, val value: Int)
    private val saved = mutableListOf<Saved>()

    private fun change(address: Int, mask: Int, value: Int) {
        if (saved.none { it.address == address && it.mask == mask })
            saved.add(Saved(address, mask, read(address).toInt()))
        write(address, value, mask)
    }

    private fun bit(pin: Int) = 1 shl (pin % 32)
    private fun enable(pin: Int) = gpio + if (pin < 32) 0x20 else 0x2C
    private fun output(pin: Int) = gpio + if (pin < 32) 4 else 0x10
    private fun input(pin: Int) = gpio + if (pin < 32) 0x3C else 0x40
    private fun level(pin: Int) = (read(input(pin)).toInt() and bit(pin)) != 0
    private fun drive(pin: Int, low: Boolean) = write(enable(pin), if (low) bit(pin) else 0, bit(pin))

    private fun prepare(pin: Int, chip: EspChip, high: Boolean = false) {
        change(enable(pin), bit(pin), 0)
        change(output(pin), bit(pin), if (high) bit(pin) else 0)
        change(gpio + 0x554 + pin * 4, if (chip == EspChip.C3) 0x7FF else 0xFFF,
            if (chip == EspChip.C3) 128 or (1 shl 9) else 256 or (1 shl 10))
        change(gpio + 0x74 + pin * 4, 4, 0)
        change(mux + 4 + pin * 4, 0x7380, if (high) 0x1200 else 0x1300)
    }

    private fun restore() {
        // Disable any probe outputs before restoring the saved mux and output latches.
        val enables = saved.filter { it.address == gpio + 0x20 || it.address == gpio + 0x2C }
        var failure: Exception? = null
        fun restoreOne(address: Int, value: Int, mask: Int) {
            try { write(address, value, mask) } catch (e: Exception) { failure = e }
        }
        enables.forEach { restoreOne(it.address, 0, it.mask) }
        saved.asReversed().filterNot { it in enables }.forEach { restoreOne(it.address, it.value, it.mask) }
        enables.forEach { restoreOne(it.address, it.value, it.mask) }
        saved.clear()
        failure?.let { throw IllegalStateException("GPIO restore failed; reconnect before flashing", it) }
    }

    private inner class Bus(private val sda: Int, private val scl: Int) {
        private fun data(low: Boolean) = drive(sda, low)
        private fun clock(low: Boolean) {
            drive(scl, low)
            if (!low && !level(scl) && !level(scl)) error("I2C clock held low")
        }
        private fun start() {
            data(false); clock(false)
            check(level(sda)) { "I2C data held low" }
            data(true); clock(true)
        }
        private fun stop() { clock(true); data(true); clock(false); data(false) }
        private fun send(value: Int): Boolean {
            for (i in 7 downTo 0) {
                data((value and (1 shl i)) == 0); clock(false); clock(true)
            }
            data(false); clock(false)
            val ack = !level(sda)
            clock(true)
            return ack
        }
        private fun receive(ack: Boolean): Int {
            var value = 0
            data(false)
            repeat(8) { clock(false); value = (value shl 1) or (if (level(sda)) 1 else 0); clock(true) }
            data(ack); clock(false); clock(true); data(false)
            return value
        }
        fun read(addr: Int, reg: Int, length: Int = 1, wide: Boolean = false): ByteArray? {
            start()
            try {
                if (!send(addr shl 1)) return null
                if (wide && !send(reg ushr 8)) return null
                if (!send(reg and 255)) return null
                start()
                if (!send((addr shl 1) or 1)) return null
                return ByteArray(length) { receive(it + 1 < length).toByte() }
            } finally { stop() }
        }
    }

    private fun ByteArray?.u8() = this?.get(0)?.toInt()?.and(255)
    private fun ByteArray?.u16() = this?.let { (it[0].toInt() and 255) or ((it[1].toInt() and 255) shl 8) }

    fun detect(chip: EspChip): ModelDetection.Hardware {
        try {
            if (chip == EspChip.C3) {
                // GPIO20 is UART0 RX; only probe from the native USB-JTAG ROM transport.
                check((read(0x3FCDF07C) and 0xFFL) == 3L) { "C3 probe requires native USB Serial/JTAG" }
                prepare(20, chip); prepare(0, chip)
                val bus = Bus(20, 0)
                fun score(): Int {
                    val soc = bus.read(0x55, 0x2C, 2).u16()
                    val mv = if (soc != null && soc in 0..100) bus.read(0x55, 8, 2).u16() else null
                    val sec = bus.read(0x68, 0).u8()
                    val imu = bus.read(0x6B, 0).u8() == 5 || bus.read(0x6A, 0).u8() == 5
                    return (if (mv != null && mv in 2500..5000) 1 else 0) +
                        (if (sec != null && (sec and 15) <= 9 && ((sec ushr 4) and 7) <= 5) 1 else 0) +
                        (if (imu) 1 else 0)
                }
                val a = score(); val b = score()
                return ModelDetection.Hardware(c3Scores = a to b)
            }
            // Both documented S3 boards share GPIO1 rail. GPIO2 is Pro touch
            // power (active low) or a Classic active-low key; never drive it high.
            // No reset/INT/frontlight pins are driven, including GPIO10.
            prepare(1, chip, high = true); write(enable(1), bit(1), bit(1))
            prepare(2, chip); drive(2, true)
            Thread.sleep(150)
            prepare(39, chip); prepare(38, chip)
            val bus = Bus(39, 38)
            fun touch(): Boolean = listOf(0x5D, 0x14).any { addr ->
                val id = bus.read(addr, 0x8140, 4, true)
                id != null && id.copyOfRange(0, 3).contentEquals(byteArrayOf(57, 49, 49))
            }
            fun imu() = bus.read(0x6B, 0).u8() == 5 || bus.read(0x6A, 0).u8() == 5
            val t1 = touch(); val i1 = imu()
            val t2 = touch(); val i2 = imu()
            return ModelDetection.Hardware(touch = t1 && t2, classicImu = i1 && i2)
        } finally { restore() }
    }
}
