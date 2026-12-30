package com.xteink.flasher.flash

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import com.xteink.flasher.esp.EspBootloader
import com.xteink.flasher.esp.EspCommandExecutor
import com.xteink.flasher.esp.EspFlashReader
import com.xteink.flasher.esp.EspFlashWriter
import com.xteink.flasher.usb.CdcAcmDevice
import com.xteink.flasher.util.Logger
import java.security.MessageDigest

/**
 * Orchestrates all flash operations for Xteink X3/X4 family (ESP32-C3/S3).
 * Provides 6 modes: app-only flash, full flash, slot switch, OTA status, backup, restore.
 */
class FlashEngine(
    private val device: CdcAcmDevice,
    private val logger: Logger,
    private val baudRate: Int = 460800,
    private val profile: FlashProfile = FlashProfile.X4
) {
    private val executor = EspCommandExecutor(device)
    private val bootloader = EspBootloader(executor)
    private val flashWriter = EspFlashWriter(executor)
    private val flashReader = EspFlashReader(executor)

    private val cancellation = OperationCancellation()

    /** Acquires the same reader's current USB serial port, before and after a ROM reset. */
    var reconnectHandler: ((CdcAcmDevice.DeviceInfo) -> Pair<UsbDevice, UsbDeviceConnection>?)? = null

    fun prepareOperation() = cancellation.reset()

    fun cancel() {
        if (!cancellation.request()) logger.warn("Cancellation disabled after erase begins. Keep USB connected until verification finishes.")
    }

    private fun checkCancelled() = cancellation.check()

    private fun beginDestructive() = cancellation.beginDestructive()

    /**
     * Connect to the device: enter bootloader, sync, SPI attach, set params.
     */
    private fun connectRom(progress: (FlashProgress) -> Unit): EspChip {
        // A live ROM session can be reused, but a failed read invalidates it.
        if (device.isOpen() && device.romSessionReady) {
            val magic = try { bootloader.readChipMagic() } catch (e: Exception) {
                logger.warn("Previous ROM connection is no longer usable: ${e.message}")
                device.closeConnection()
                null
            }
            if (magic != null) {
                return EspChip.fromMagic(magic)
                    ?: throw FlashException("Unsupported chip in existing ROM session")
            }
        }
        progress(FlashProgress.Connecting)
        logger.info("Connecting to USB device...")
        val handler = reconnectHandler
            ?: throw FlashException("USB reconnection handler unavailable")

        // Never send DTR/RTS through a cached descriptor after a reboot or failed operation.
        // Reacquire from Android's current device list, then try SYNC first (manual ROM mode).
        var identity = device.getDeviceInfo()
        RomConnectionFlow.connect(
            reopen = { stage ->
                checkCancelled()
                logger.info("Acquiring current USB serial port ($stage)...")
                val result = handler(identity)
                    ?: throw FlashException("No matching USB serial port ($stage). Exit USB Drive mode or enter ROM manually, then retry. Connect only one reader.")
                if (!device.reconnect(result.first, result.second)) {
                    device.closeConnection()
                    throw FlashException("Failed to claim current USB serial interface ($stage)")
                }
                identity = device.getDeviceInfo()
                logger.ok("Current USB serial port acquired")
            },
            sync = { retries ->
                checkCancelled()
                progress(FlashProgress.Syncing)
                bootloader.sync(retries) { checkCancelled() }
            },
            enter = {
                progress(FlashProgress.Connecting)
                logger.info("Entering bootloader via DTR/RTS on current USB port...")
                try {
                    if (!device.enterBootloader()) logger.warn("CDC control transfers were not acknowledged; checking for ROM re-enumeration")
                } catch (e: Exception) {
                    logger.warn("USB control transfer interrupted: ${e.message}; checking for ROM re-enumeration")
                }
            },
            close = device::closeConnection,
            onAlreadyInRom = { logger.ok("Reader already responds in ROM; no DTR/RTS reset needed") }
        )
        logger.ok("Bootloader synced")

        if (baudRate != 115200) {
            logger.info("Changing baud rate to $baudRate...")
            bootloader.changeBaud(baudRate)
            device.setLineCoding(baudRate)
            Thread.sleep(50)
            executor.clearInput()
            logger.ok("Baud rate: $baudRate")
        }

        val chipProbe = bootloader.readChipMagic()
        val detected = EspChip.fromMagic(chipProbe)
            ?: throw FlashException("Unsupported chip probe: 0x${chipProbe.toString(16)}")
        device.romSessionReady = true
        return detected
    }

    /** ROM probe: reads eFuse and temporarily configures documented GPIO/I2C pins, restoring them. */
    fun identify(progress: (FlashProgress) -> Unit): ModelDetection.Result {
        val chip = connectRom(progress)
        progress(FlashProgress.Preparing)
        val prefix = if (chip == EspChip.S3) {
            try {
                ModelDetection.decodeS3Prefix(
                    bootloader.readRegister(ModelDetection.S3_USER_WORD0),
                    bootloader.readRegister(ModelDetection.S3_USER_WORD1)
                )
            } catch (_: Exception) {
                logger.warn("Factory model prefix unavailable")
                null
            }
        } else null
        val hardware = try {
            HardwareProbe(bootloader::readRegister, bootloader::writeRegister).detect(chip)
        } catch (e: Exception) {
            if (e.message?.startsWith("GPIO restore failed") == true) throw e
            logger.warn("Hardware fingerprint unavailable: ${e.message}")
            ModelDetection.Hardware()
        }
        return ModelDetection.classify(chip, prefix, hardware)
            .also { logger.info(it.evidence) }
    }

    fun connect(progress: (FlashProgress) -> Unit) {
        val result = identify(progress)
        // Mark the session busy until a read-only operation completes or a reboot closes it.
        device.romSessionReady = false
        if (result.conflict) throw FlashException("Conflicting hardware and factory identity; reconnect and investigate")
        if (result.chip != profile.chip) {
            throw FlashException("Detected ${result.chip.displayName}, selected ${profile.title} requires ${profile.chip.displayName}")
        }
        if (result.profile != null && result.profile != profile) {
            throw FlashException("Hardware/factory identity suggests ${result.profile.title}; selected ${profile.title}. Disconnect and review the model.")
        }
        logger.ok("Detected ${result.chip.displayName}; selected model: ${profile.title}")
        flashWriter.blockSize = EspFlashWriter.ROM_BLOCK_SIZE
        progress(FlashProgress.Preparing)
        bootloader.requirePlainFlash(result.chip.imageId)
        bootloader.spiAttach()
        val id = bootloader.readFlashId()
        if (!FlashConfig.is16MiBJedec(id)) throw FlashException("Expected physical 16 MiB flash; JEDEC ID=0x${id.toString(16)}")
        bootloader.spiSetParams16MB()
        logger.ok("Flash params: 16 MiB")

    }

    /**
     * Mode 1: Flash app binary to a single OTA slot + switch active.
     */
    fun flashAppOnly(
        appData: ByteArray,
        slot: Int,
        progress: (FlashProgress) -> Unit
    ) {
        checkCancelled()
        require(slot == 0 || slot == 1) { "Slot must be 0 or 1" }

        FirmwareValidation.image(appData, profile, profile.appSlotSize, "Application")

        connect(progress)

        validateConnectedLayout()
        val addr = profile.slotAddress(slot)
        val current = OtadataBuilder.parse(flashReader.readFlash(FlashConfig.OTADATA_ADDR, FlashConfig.OTADATA_SIZE))
        if (current.activeSlot == slot) logger.warn("Overwriting currently selected OTA slot; interruption can prevent boot")
        logger.info("Writing app to slot $slot (0x${addr.toString(16).uppercase()})...")
        checkCancelled()

        beginDestructive()
        progress(FlashProgress.Writing("app slot $slot", 0, appData.size))
        val started = System.currentTimeMillis()
        flashWriter.writeFlash(addr, appData) { written, total ->
            checkCancelled()
            progress(FlashProgress.Writing("app slot $slot", written, total))
        }
        logger.ok("App written to slot $slot (${formatSpeed(appData.size, started)})")
        verifyRegion(addr, appData, progress)

        writeOtadata(slot, progress)
        resetAfterOperation()

        progress(FlashProgress.Complete(true, "App flashed to slot $slot"))
        logger.ok("Flash complete. Active slot: $slot")
    }

    /**
     * Mode 2: Full flash — bootloader + partitions + otadata + app0 + app1.
     */
    fun flashFull(
        bootloaderData: ByteArray,
        partitionsData: ByteArray,
        appData: ByteArray,
        activeSlot: Int,
        progress: (FlashProgress) -> Unit
    ) {
        checkCancelled()
        require(activeSlot == 0 || activeSlot == 1) { "Slot must be 0 or 1" }

        FirmwareValidation.image(appData, profile, profile.appSlotSize, "Application")
        FirmwareValidation.image(bootloaderData, profile, FlashConfig.PARTITIONS_ADDR, "Bootloader")
        FirmwareValidation.partitionTable(partitionsData, profile)

        connect(progress)

        // Write bootloader
        logger.info("Writing bootloader...")
        checkCancelled()
        beginDestructive()
        progress(FlashProgress.Writing("bootloader", 0, bootloaderData.size))
        flashWriter.writeFlash(FlashConfig.BOOTLOADER_ADDR, bootloaderData) { w, t ->
            progress(FlashProgress.Writing("bootloader", w, t))
        }
        verifyRegion(FlashConfig.BOOTLOADER_ADDR, bootloaderData, progress)
        logger.ok("Bootloader written and verified")

        // Write partitions
        logger.info("Writing partition table...")
        checkCancelled()
        flashWriter.writeFlash(FlashConfig.PARTITIONS_ADDR, partitionsData) { w, t ->
            progress(FlashProgress.Writing("partitions", w, t))
        }
        verifyRegion(FlashConfig.PARTITIONS_ADDR, partitionsData, progress)
        logger.ok("Partition table written and verified")

        // Write app to slot 0
        logger.info("Writing app to slot 0...")
        checkCancelled()
        flashWriter.writeFlash(FlashConfig.APP0_ADDR, appData) { w, t ->
            progress(FlashProgress.Writing("app0", w, t))
        }
        verifyRegion(FlashConfig.APP0_ADDR, appData, progress)
        logger.ok("App written to slot 0 and verified")

        // Write same app to slot 1
        logger.info("Writing app to slot 1...")
        checkCancelled()
        flashWriter.writeFlash(profile.app1Address, appData) { w, t ->
            progress(FlashProgress.Writing("app1", w, t))
        }
        verifyRegion(profile.app1Address, appData, progress)
        logger.ok("App written to slot 1 and verified")

        writeOtadata(activeSlot, progress)
        resetAfterOperation()

        progress(FlashProgress.Complete(true, "Full flash complete. Active slot: $activeSlot"))
        logger.ok("Full flash complete")
    }

    /**
     * Mode 3: Switch active OTA slot without flashing.
     */
    fun switchSlot(slot: Int, progress: (FlashProgress) -> Unit) {
        checkCancelled()
        require(slot == 0 || slot == 1) { "Slot must be 0 or 1" }

        connect(progress)
        validateConnectedLayout()
        FirmwareValidation.slotStructure(profile, "Selected OTA slot") { offset, size ->
            checkCancelled()
            flashReader.readFlash(profile.slotAddress(slot) + offset, size)
        }
        writeOtadata(slot, progress)
        resetAfterOperation()

        progress(FlashProgress.Complete(true, "Active slot switched to $slot"))
        logger.ok("Active slot: $slot")
    }

    /**
     * Mode 4: Read current OTA status.
     */
    fun readOtaStatus(progress: (FlashProgress) -> Unit): OtadataBuilder.OtaStatus {
        checkCancelled()
        connect(progress)

        validateConnectedLayout()
        logger.info("Reading otadata from 0x${FlashConfig.OTADATA_ADDR.toString(16).uppercase()}...")
        checkCancelled()

        val otadata = flashReader.readFlash(
            FlashConfig.OTADATA_ADDR,
            FlashConfig.OTADATA_SIZE
        ) { read, total ->
            checkCancelled()
            progress(FlashProgress.Reading(read, total))
        }

        val status = OtadataBuilder.parse(otadata)

        if (status.isErased) {
            logger.info("OTA state: erased (no active slot)")
        } else {
            logger.info("ota_seq: 0x${status.otaSeq.toString(16).uppercase()} (${status.otaSeq})")
            logger.info("CRC: 0x${status.storedCrc.toString(16).uppercase().padStart(8, '0')} " +
                "(expected 0x${status.expectedCrc.toString(16).uppercase().padStart(8, '0')}) " +
                if (status.crcValid) "[OK]" else "[MISMATCH]")
            if (status.activeSlot in 0..1) {
                logger.info("Active slot: ${status.activeSlot} (app${status.activeSlot})")
                logger.info("Address: 0x${profile.slotAddress(status.activeSlot).toString(16).uppercase()}")
            } else {
                logger.warn("No valid OTA selection entry")
            }
        }

        device.romSessionReady = true
        return status
    }

    /**
     * Mode 5: Backup entire 16 MB flash.
     */
    fun backupFlash(deviceBound: Boolean, progress: (FlashProgress) -> Unit): ByteArray {
        checkCancelled()
        connect(progress)

        val identity = if (deviceBound) readFactoryIdentity() else null
        logger.info("Reading entire flash (16 MB)...")
        logger.info("This may take a while at $baudRate baud")

        checkCancelled()
        val data = flashReader.readFlash(0, profile.flashSize) { read, total ->
            checkCancelled()
            progress(FlashProgress.Reading(read, total))
        }

        // Compare host data with a device-calculated digest before publishing the raw backup.
        verifyFlashBytes(data, progress)
        try {
            FirmwareValidation.fullImage(data, profile)
            logger.ok("Backup structure matches ${profile.title}")
        } catch (e: IllegalArgumentException) {
            // Preserve a damaged reader's raw image for diagnostics, but never claim it is restorable.
            logger.warn("Raw backup captured for recovery analysis; normal restore rejects this image: ${e.message}")
        }
        progress(FlashProgress.Verifying)
        val sha256 = MessageDigest.getInstance("SHA-256").digest(data)
        val shaHex = sha256.joinToString("") { "%02x".format(it) }
        logger.ok("SHA-256: $shaHex")

        // Read-only operation leaves ROM connected; disconnect can reset it safely.
        device.romSessionReady = true
        // The ViewModel reports completion only after file storage/read-back succeeds.
        return if (identity != null) BoundBackup.encode(data, profile, identity) else data
    }

    /**
     * Mode 6: Restore flash from backup.
     */
    fun restoreFlash(backupData: ByteArray, progress: (FlashProgress) -> Unit) {
        checkCancelled()

        val decoded = BoundBackup.decode(backupData, profile)
        FirmwareValidation.fullImage(decoded.raw, profile)

        connect(progress)
        if (decoded.identity != null) {
            BoundBackup.requireSameDevice(decoded.identity, readFactoryIdentity())
            logger.ok("Backup identity matches this physical reader")
        } else logger.warn("Raw BIN has no physical-reader identity; restore relies on user confirmation")

        logger.info("Restoring flash from backup (${decoded.raw.size} bytes)...")
        checkCancelled()

        beginDestructive()
        progress(FlashProgress.Writing("full flash", 0, decoded.raw.size))
        flashWriter.writeFlash(0, decoded.raw) { written, total ->
            checkCancelled()
            progress(FlashProgress.Writing("full flash", written, total))
        }

        // ROM FLASH_END exits the loader even with reboot=false; verify before that command.
        verifyFlashBytes(decoded.raw, progress)
        logger.ok("Flash restored and verified byte-for-byte by ROM MD5")
        resetAfterOperation()

        progress(FlashProgress.Complete(true, "Flash restored from backup"))
    }

    private fun readFactoryIdentity(): ByteArray {
        // esptool v4.8.1 C3/S3 MAC_EFUSE_REG (factory eFuse, read-only).
        val address = if (profile.chip == EspChip.C3) 0x60008844 else 0x60007044
        return BoundBackup.identity(profile.chip, bootloader.readRegister(address), bootloader.readRegister(address + 4))
    }

    private fun verifyFlashBytes(data: ByteArray, progress: (FlashProgress) -> Unit) = verifyRegion(0, data, progress)

    private fun verifyRegion(address: Int, data: ByteArray, progress: (FlashProgress) -> Unit) {
        checkCancelled()
        progress(FlashProgress.Verifying)
        val expected = MessageDigest.getInstance("MD5").digest(data).joinToString("") { "%02x".format(it) }
        val actual = bootloader.flashMd5(address, data.size)
        if (actual != expected) throw FlashException("Flash MD5 mismatch at 0x${address.toString(16)}; do not trust this image")
        checkCancelled()
        logger.ok("Flash MD5 matches: $actual")
    }

    /**
     * Write otadata for a specific slot.
     */
    private fun validateConnectedLayout() {
        checkCancelled()
        FirmwareValidation.partitionTable(flashReader.readFlash(FlashConfig.PARTITIONS_ADDR, 0x1000), profile)
    }

    private fun writeOtadata(slot: Int, progress: (FlashProgress) -> Unit) {
        checkCancelled()

        val existing = flashReader.readFlash(FlashConfig.OTADATA_ADDR, FlashConfig.OTADATA_SIZE)
        val update = OtadataBuilder.planUpdate(existing, slot)
        val address = FlashConfig.OTADATA_ADDR + update.addressOffset
        logger.info("Writing alternate OTA sector for slot $slot (ota_seq=${update.sequence})...")
        beginDestructive()
        progress(FlashProgress.Writing("otadata", 0, update.bytes.size))
        flashWriter.writeFlash(address, update.bytes) { w, t ->
            progress(FlashProgress.Writing("otadata", w, t))
        }
        verifyRegion(address, update.bytes, progress)
        val selected = OtadataBuilder.parse(flashReader.readFlash(FlashConfig.OTADATA_ADDR, FlashConfig.OTADATA_SIZE))
        if (selected.activeSlot != slot || selected.otaSeq != update.sequence) throw FlashException("OTA selection verification failed")
        logger.ok("Otadata written and verified for slot $slot")
    }

    private fun formatSpeed(bytes: Int, startedMs: Long): String {
        val elapsedMs = (System.currentTimeMillis() - startedMs).coerceAtLeast(1)
        val seconds = elapsedMs / 1000.0
        val kibPerSecond = bytes / 1024.0 / seconds
        return "%.1f s, %.1f KiB/s".format(seconds, kibPerSecond)
    }

    private fun resetAfterOperation() {
        device.romSessionReady = false
        logger.info("Rebooting device...")
        RomConnectionFlow.reboot(
            request = {
                if (profile.chip == EspChip.S3) {
                    // ESP32-S3 USB Serial/JTAG RTS resets the core, not necessarily
                    // the whole SoC. Use the same RTC watchdog sequence as esptool.
                    try {
                        bootloader.watchdogResetS3()
                        logger.ok("S3 watchdog reset requested; firmware startup is not confirmed")
                    } catch (e: Exception) {
                        logger.warn("S3 watchdog reset not confirmed: ${e.message}. If the reader does not start, restart it manually.")
                    }
                } else {
                    val acknowledged = flashWriter.flashEnd(reboot = true)
                    // Retain the proven C3 reset sequence for existing readers.
                    try { device.resetDevice() } catch (_: Exception) {}
                    if (acknowledged) logger.ok("ROM accepted reboot request; firmware startup is not confirmed")
                    else logger.warn("Reboot not confirmed; restart the reader manually if necessary")
                }
            },
            close = {
                // A successful write is not evidence that the old USB handle still exists.
                device.closeConnection()
                logger.info("Old USB connection closed; next operation will acquire a fresh port")
            }
        )
    }

    class FlashException(message: String) : Exception(message)
    class FlashCancelledException : Exception("Operation cancelled")
}
