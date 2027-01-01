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

    /** A failed/cancelled operation must never leave a reusable stale ROM session.
     * Do not reset blindly after a partial destructive operation. */
    fun closeFailedOperation() = device.closeConnection()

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

        val chipProbe = bootloader.readChipMagic()
        val detected = EspChip.fromMagic(chipProbe)
            ?: throw FlashException("Unsupported chip probe: 0x${chipProbe.toString(16)}")
        // esptool disables these watchdogs immediately after ROM connect,
        // before any slow GPIO/I2C reads or time waiting on the UI.
        if (detected == EspChip.S3) {
            bootloader.requirePlainFlash(detected.imageId)
            bootloader.prepareS3UsbWatchdogs()
            logger.info("S3 ROM console: ${bootloader.s3RomConsole()}; USB watchdog preparation complete")
        }
        if (baudRate != 115200) {
            logger.info("Changing baud rate to $baudRate...")
            bootloader.changeBaud(baudRate)
            device.setLineCoding(baudRate)
            Thread.sleep(50)
            executor.clearInput()
            logger.ok("Baud rate: $baudRate")
        }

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
            } catch (e: EspCommandExecutor.EspException) {
                device.closeConnection()
                throw e
            } catch (_: Exception) {
                logger.warn("Factory model prefix unavailable")
                null
            }
        } else null
        val hardware = try {
            HardwareProbe(bootloader::readRegister, bootloader::writeRegister).detect(chip)
        } catch (e: Exception) {
            if (e is EspCommandExecutor.EspException || e.message?.startsWith("GPIO restore failed") == true) {
                device.closeConnection()
                throw e
            }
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
        s3BootMode: S3BootMode = S3BootMode.MANUAL_POWER,
        progress: (FlashProgress) -> Unit
    ) {
        checkCancelled()
        require(slot == 0 || slot == 1) { "Slot must be 0 or 1" }

        FirmwareValidation.image(appData, profile, profile.appSlotSize, "Application")

        connect(progress)

        val existing = readPreflight(progress) {
            validateConnectedLayout()
            readOtadata()
        }
        val addr = profile.slotAddress(slot)
        val current = OtadataBuilder.parse(existing)
        val update = OtadataBuilder.planUpdate(existing, slot)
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

        writeOtadata(slot, progress, existing, update)
        val reset = resetAfterOperation(s3BootMode)

        progress(FlashProgress.Complete(true, "App and OTA slot $slot verified. $reset"))
        logger.ok("Flash verified. Selected OTA slot: $slot; firmware startup not verified")
    }

    /**
     * Mode 2: Full flash — bootloader + partitions + otadata + app0 + app1.
     */
    fun flashFull(
        bootloaderData: ByteArray,
        partitionsData: ByteArray,
        appData: ByteArray,
        activeSlot: Int,
        s3BootMode: S3BootMode = S3BootMode.MANUAL_POWER,
        progress: (FlashProgress) -> Unit
    ) {
        checkCancelled()
        require(activeSlot == 0 || activeSlot == 1) { "Slot must be 0 or 1" }

        FirmwareValidation.image(appData, profile, profile.appSlotSize, "Application")
        FirmwareValidation.image(bootloaderData, profile, FlashConfig.PARTITIONS_ADDR, "Bootloader")
        FirmwareValidation.partitionTable(partitionsData, profile)

        connect(progress)

        val existing = readPreflight(progress) { readOtadata() }
        val update = OtadataBuilder.planUpdate(existing, activeSlot)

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

        writeOtadata(activeSlot, progress, existing, update)
        val reset = resetAfterOperation(s3BootMode)

        progress(FlashProgress.Complete(true, "Full flash and OTA slot $activeSlot verified. $reset"))
        logger.ok("Full flash complete")
    }

    /**
     * Mode 3: Switch active OTA slot without flashing.
     */
    fun switchSlot(slot: Int, s3BootMode: S3BootMode = S3BootMode.MANUAL_POWER, progress: (FlashProgress) -> Unit) {
        checkCancelled()
        require(slot == 0 || slot == 1) { "Slot must be 0 or 1" }

        connect(progress)
        val existing = readPreflight(progress) {
            validateConnectedLayout()
            FirmwareValidation.slotStructure(profile, "Selected OTA slot") { offset, size ->
                checkCancelled()
                flashReader.readFlash(profile.slotAddress(slot) + offset, size)
            }
            readOtadata()
        }
        writeOtadata(slot, progress, existing, OtadataBuilder.planUpdate(existing, slot))
        val reset = resetAfterOperation(s3BootMode)

        progress(FlashProgress.Complete(true, "OTA slot $slot selected and verified. $reset"))
        logger.ok("Selected OTA slot: $slot; firmware startup not verified")
    }

    /**
     * Mode 4: Read current OTA status.
     */
    fun readOtaStatus(progress: (FlashProgress) -> Unit): OtadataBuilder.OtaStatus {
        checkCancelled()
        connect(progress)

        logger.info("Reading otadata from 0x${FlashConfig.OTADATA_ADDR.toString(16).uppercase()}...")
        checkCancelled()

        val otadata = readPreflight(progress) {
            validateConnectedLayout()
            flashReader.readFlash(FlashConfig.OTADATA_ADDR, FlashConfig.OTADATA_SIZE) { read, total ->
                checkCancelled()
                progress(FlashProgress.Reading(read, total))
            }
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
        val reset = resetAfterOperation()

        progress(FlashProgress.Complete(true, "Flash restored and verified. $reset"))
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

    private fun readOtadata(): ByteArray {
        val data = flashReader.readFlash(FlashConfig.OTADATA_ADDR, FlashConfig.OTADATA_SIZE)
        // Detect a bad preflight read before any erase, not only after writing.
        val expected = MessageDigest.getInstance("MD5").digest(data).joinToString("") { "%02x".format(it) }
        if (bootloader.flashMd5(FlashConfig.OTADATA_ADDR, data.size) != expected)
            throw EspCommandExecutor.EspException("OTA preflight MD5 mismatch")
        return data
    }

    /** Retry only transport failures during read-only preflight, on a fresh ROM session. */
    private fun <T> readPreflight(progress: (FlashProgress) -> Unit, read: () -> T): T =
        ReadOnlyRetry.once(read) { e ->
            logger.warn("Preflight transport failed: ${e.message}; reconnecting once before any write")
            device.closeConnection()
            checkCancelled()
            connect(progress)
        }

    private fun writeOtadata(slot: Int, progress: (FlashProgress) -> Unit, existing: ByteArray, update: OtadataBuilder.Update) {
        checkCancelled()
        val address = FlashConfig.OTADATA_ADDR + update.addressOffset
        logger.info("Writing alternate OTA sector for slot $slot (ota_seq=${update.sequence})...")
        beginDestructive()
        progress(FlashProgress.Writing("otadata", 0, update.bytes.size))
        flashWriter.writeFlash(address, update.bytes) { w, t ->
            progress(FlashProgress.Writing("otadata", w, t))
        }
        verifyRegion(address, update.bytes, progress)
        // Verify both sectors, including the preserved fallback, in one ROM digest command.
        val expected = existing.copyOf().apply { update.bytes.copyInto(this, update.addressOffset) }
        verifyRegion(FlashConfig.OTADATA_ADDR, expected, progress)
        val selected = OtadataBuilder.parse(expected)
        if (selected.activeSlot != slot || selected.otaSeq != update.sequence) throw FlashException("OTA selection verification failed")
        logger.ok("Both OTA sectors verified by ROM MD5; selected slot $slot")
    }

    private fun formatSpeed(bytes: Int, startedMs: Long): String {
        val elapsedMs = (System.currentTimeMillis() - startedMs).coerceAtLeast(1)
        val seconds = elapsedMs / 1000.0
        val kibPerSecond = bytes / 1024.0 / seconds
        return "%.1f s, %.1f KiB/s".format(seconds, kibPerSecond)
    }

    /** Read-only disconnect must clear the S3 force-download latch too.
     * If ROM is no longer verified, only close the stale descriptor. */
    fun releaseReadOnlySession(chip: EspChip?) {
        if (chip != null && device.isOpen() && device.romSessionReady)
            resetAfterOperation(S3BootMode.NATIVE_AUTO, chip = chip, afterWrite = false)
        else device.closeConnection()
    }

    private fun resetAfterOperation(s3BootMode: S3BootMode = S3BootMode.MANUAL_POWER, chip: EspChip = profile.chip, afterWrite: Boolean = true): String {
        device.romSessionReady = false
        if (chip == EspChip.S3 && s3BootMode == S3BootMode.MANUAL_POWER) {
            // CrossPoint web flasher deliberately skips X4 Pro hard reset.
            // Keep the ROM available for another operation; let physical Power
            // start firmware that requires a button-held boot.
            device.closeConnection()
            val message = "No automatic reset requested. Unplug/replug USB and hold Power to boot; or run another operation while ROM is available."
            logger.info(message)
            return message
        }
        logger.info("Rebooting device...")
        val legacyS3Reset = s3BootMode == S3BootMode.LEGACY_COMPATIBILITY
        var acknowledged = false
        RomConnectionFlow.reboot(
            request = {
                try {
                    if (chip == EspChip.S3) {
                        // Compatibility path intentionally does not depend on extra ROM reads.
                        val console = if (legacyS3Reset) -1 else bootloader.s3RomConsole()
                        val strapHigh = if (legacyS3Reset) false else bootloader.s3SpiBootStrapHigh()
                        if (!legacyS3Reset) logger.info("S3 reset: ROM console=$console; SPI boot strap high=$strapHigh")
                        when (S3ResetPolicy.select(console, strapHigh, s3BootMode)) {
                            S3ResetPolicy.Path.MANUAL_POWER -> error("Manual mode handled before reset")
                            S3ResetPolicy.Path.LEGACY_FLASH_END_RTS -> {
                                // Explicit compatibility mode from 1.1.5; do not reopen
                                // the port just to reset an already restarted reader.
                                logger.info("S3 compatibility reset: FLASH_END + RTS (1.1.5)")
                                val end = try { flashWriter.flashEnd(reboot = true) }
                                    catch (e: Exception) { logger.warn("FLASH_END: ${e.message}"); false }
                                val rts = try { device.resetDevice() } catch (_: Exception) { false }
                                acknowledged = end || rts
                            }
                            S3ResetPolicy.Path.NATIVE_RTS -> {
                                bootloader.clearS3ForceDownload()
                                logger.info("S3 native RTS reset (no watchdog)")
                                acknowledged = device.resetDevice(200)
                            }
                            S3ResetPolicy.Path.OTG_WATCHDOG -> {
                                bootloader.clearS3ForceDownload()
                                logger.info("S3 USB-OTG with low strap: watchdog reset; release boot buttons")
                                acknowledged = bootloader.watchdogResetS3()
                            }
                        }
                    } else {
                        // Preserve the established C3 reset sequence.
                        if (afterWrite) acknowledged = flashWriter.flashEnd(reboot = true)
                        try { if (device.resetDevice()) acknowledged = true } catch (_: Exception) {}
                    }
                } catch (e: Exception) {
                    logger.warn("Reboot request not confirmed: ${e.message}")
                }
            },
            close = {
                device.closeConnection()
                logger.info("Old USB connection closed")
            }
        )
        // E-ink may display the previous frame until the new app refreshes it.
        // Leave time for USB re-enumeration; next operation opens a fresh port.
        if (afterWrite) Thread.sleep(2000)
        val message = if (acknowledged) "Reset requested; startup not verified."
            else "Reset unconfirmed. Hold Power to restart the reader if it has not started."
        logger.info(message)
        return message
    }

    class FlashException(message: String) : Exception(message)
    class FlashCancelledException : Exception("Operation cancelled")
}
