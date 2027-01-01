package com.xteink.flasher.ui.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.xteink.flasher.flash.BoundBackup
import com.xteink.flasher.flash.FlashProfile
import com.xteink.flasher.flash.FlashEngine
import com.xteink.flasher.flash.FlashProgress
import com.xteink.flasher.flash.OtadataBuilder
import com.xteink.flasher.flash.S3BootMode
import com.xteink.flasher.usb.CdcAcmDevice
import com.xteink.flasher.usb.UsbSerialManager
import com.xteink.flasher.util.FileUtils
import com.xteink.flasher.util.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class FlashUiState(
    val profile: FlashProfile = FlashProfile.X4,
    val appFileUri: Uri? = null,
    val appFileName: String? = null,
    val appFileSize: Long = 0,

    val bootloaderUri: Uri? = null,
    val bootloaderName: String? = null,
    val partitionsUri: Uri? = null,
    val partitionsName: String? = null,

    val selectedSlot: Int = 0,
    val isFullMode: Boolean = false,

    val isFlashing: Boolean = false,
    val canCancel: Boolean = false,
    val progressPercent: Float = 0f,
    val progressText: String = "",
    val statusMessage: String = "",

    val otaStatus: OtadataBuilder.OtaStatus? = null,

    val backupUri: Uri? = null,
    val deviceBoundBackup: Boolean = false,
    val restoreUri: Uri? = null,
    val restoreFileName: String? = null,
    val restoreFileSize: Long = 0
)

class FlashViewModel(private val application: Application) : AndroidViewModel(application) {

    val logger = Logger()

    private val _uiState = MutableStateFlow(FlashUiState())
    val uiState: StateFlow<FlashUiState> = _uiState.asStateFlow()

    private val usbManager = UsbSerialManager(application)
    private var engine: FlashEngine? = null

    // All UI operations claim the session on the main thread before launching IO.
    private fun beginOperation(): Boolean {
        if (_uiState.value.isFlashing) return false
        engine?.prepareOperation()
        _uiState.value = _uiState.value.copy(isFlashing = true, canCancel = true, progressPercent = 0f, otaStatus = null)
        return true
    }

    fun clearCdcDevice() {
        if (_uiState.value.isFlashing) return
        engine = null
        _uiState.value = FlashUiState()
    }

    fun setCdcDevice(device: CdcAcmDevice, baudRate: Int, profile: FlashProfile) {
        if (_uiState.value.isFlashing) return
        _uiState.value = FlashUiState(profile = profile)
        val eng = FlashEngine(device, logger, baudRate, profile)
        eng.reconnectHandler = usbManager::waitForReenumeration
        engine = eng
    }

    fun setAppFile(uri: Uri) {
        if (_uiState.value.isFlashing) return
        val name = FileUtils.getDisplayName(application, uri)
        val size = FileUtils.getSize(application, uri)
        _uiState.value = _uiState.value.copy(
            appFileUri = uri,
            appFileName = name,
            appFileSize = size
        )
    }

    fun setBootloaderFile(uri: Uri) {
        if (_uiState.value.isFlashing) return
        val name = FileUtils.getDisplayName(application, uri)
        _uiState.value = _uiState.value.copy(bootloaderUri = uri, bootloaderName = name)
    }

    fun setPartitionsFile(uri: Uri) {
        if (_uiState.value.isFlashing) return
        val name = FileUtils.getDisplayName(application, uri)
        _uiState.value = _uiState.value.copy(partitionsUri = uri, partitionsName = name)
    }

    fun setSlot(slot: Int) {
        if (_uiState.value.isFlashing) return
        _uiState.value = _uiState.value.copy(selectedSlot = slot)
    }

    fun setFullMode(full: Boolean) {
        if (_uiState.value.isFlashing) return
        _uiState.value = _uiState.value.copy(isFullMode = full)
    }

    fun setDeviceBoundBackup(bound: Boolean) {
        if (_uiState.value.isFlashing) return
        _uiState.value = _uiState.value.copy(deviceBoundBackup = bound, backupUri = null)
    }

    fun setBackupUri(uri: Uri) {
        if (_uiState.value.isFlashing) return
        _uiState.value = _uiState.value.copy(backupUri = uri)
    }

    fun setRestoreFile(uri: Uri) {
        if (_uiState.value.isFlashing) return
        val name = FileUtils.getDisplayName(application, uri)
        val size = FileUtils.getSize(application, uri)
        _uiState.value = _uiState.value.copy(
            restoreUri = uri,
            restoreFileName = name,
            restoreFileSize = size
        )
    }

    fun flashAppOnly(s3BootMode: S3BootMode = S3BootMode.MANUAL_POWER) {
        val eng = engine ?: return
        val uri = _uiState.value.appFileUri ?: return
        val slot = _uiState.value.selectedSlot

        if (!beginOperation()) return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                try {
                    val appData = readUriToBytes(uri, _uiState.value.profile.appSlotSize)
                    eng.flashAppOnly(appData, slot, s3BootMode) { progress ->
                        updateProgress(progress)
                    }
                } catch (e: FlashEngine.FlashCancelledException) {
                    eng.closeFailedOperation()
                    updateProgress(FlashProgress.Error("Cancelled"))
                } catch (e: Exception) {
                    eng.closeFailedOperation()
                    updateProgress(FlashProgress.Error(e.message ?: "Unknown error", e))
                } finally {
                    _uiState.value = _uiState.value.copy(isFlashing = false, canCancel = false)
                }
            }
        }
    }

    fun flashFull(s3BootMode: S3BootMode = S3BootMode.MANUAL_POWER) {
        val eng = engine ?: return
        val appUri = _uiState.value.appFileUri ?: return
        val blUri = _uiState.value.bootloaderUri ?: return
        val partUri = _uiState.value.partitionsUri ?: return
        val slot = _uiState.value.selectedSlot

        if (!beginOperation()) return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                try {
                    val appData = readUriToBytes(appUri, _uiState.value.profile.appSlotSize)
                    val blData = readUriToBytes(blUri, com.xteink.flasher.flash.FlashConfig.PARTITIONS_ADDR)
                    val partData = readUriToBytes(partUri, 0x1000)
                    eng.flashFull(blData, partData, appData, slot, s3BootMode) { progress ->
                        updateProgress(progress)
                    }
                } catch (e: FlashEngine.FlashCancelledException) {
                    eng.closeFailedOperation()
                    updateProgress(FlashProgress.Error("Cancelled"))
                } catch (e: Exception) {
                    eng.closeFailedOperation()
                    updateProgress(FlashProgress.Error(e.message ?: "Unknown error", e))
                } finally {
                    _uiState.value = _uiState.value.copy(isFlashing = false, canCancel = false)
                }
            }
        }
    }

    fun switchSlot(s3BootMode: S3BootMode = S3BootMode.MANUAL_POWER) {
        val eng = engine ?: return
        val slot = _uiState.value.selectedSlot

        if (!beginOperation()) return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                try {
                    eng.switchSlot(slot, s3BootMode) { progress -> updateProgress(progress) }
                } catch (e: Exception) {
                    eng.closeFailedOperation()
                    updateProgress(FlashProgress.Error(e.message ?: "Unknown error", e))
                } finally {
                    _uiState.value = _uiState.value.copy(isFlashing = false, canCancel = false)
                }
            }
        }
    }

    fun readOtaStatus() {
        val eng = engine ?: return

        if (!beginOperation()) return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                try {
                    val status = eng.readOtaStatus { progress -> updateProgress(progress) }
                    _uiState.value = _uiState.value.copy(otaStatus = status)
                } catch (e: Exception) {
                    eng.closeFailedOperation()
                    updateProgress(FlashProgress.Error(e.message ?: "Unknown error", e))
                } finally {
                    _uiState.value = _uiState.value.copy(isFlashing = false, canCancel = false)
                }
            }
        }
    }

    fun backupFlash() {
        val eng = engine ?: return
        val backupUri = _uiState.value.backupUri ?: return

        if (!beginOperation()) return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                try {
                    val data = eng.backupFlash(_uiState.value.deviceBoundBackup) { progress -> updateProgress(progress) }
                    application.contentResolver.openOutputStream(backupUri, "wt")?.use { output ->
                        output.write(data)
                    } ?: throw Exception("Cannot open backup file for writing")
                    // Reopen the selected SAF document and verify exactly the bytes persisted.
                    val saved = readUriToBytes(backupUri, BoundBackup.FILE_SIZE)
                    if (!data.contentEquals(saved)) throw IllegalStateException("Saved backup differs from verified flash data")
                    logger.ok("Backup saved and read-back verified (${data.size} bytes)")
                    updateProgress(FlashProgress.Complete(true, "Backup saved"))
                } catch (e: Exception) {
                    eng.closeFailedOperation()
                    updateProgress(FlashProgress.Error(e.message ?: "Unknown error", e))
                } finally {
                    _uiState.value = _uiState.value.copy(isFlashing = false, canCancel = false)
                }
            }
        }
    }

    fun restoreFlash() {
        val eng = engine ?: return
        val restoreUri = _uiState.value.restoreUri ?: return

        if (!beginOperation()) return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                try {
                    val data = readUriToBytes(restoreUri, BoundBackup.FILE_SIZE)
                    eng.restoreFlash(data) { progress -> updateProgress(progress) }
                } catch (e: Exception) {
                    eng.closeFailedOperation()
                    updateProgress(FlashProgress.Error(e.message ?: "Unknown error", e))
                } finally {
                    _uiState.value = _uiState.value.copy(isFlashing = false, canCancel = false)
                }
            }
        }
    }

    fun cancelFlash() {
        engine?.cancel()
    }

    fun clearLog() {
        logger.clear()
    }

    private fun updateProgress(progress: FlashProgress) {
        when (progress) {
            is FlashProgress.Connecting -> {
                _uiState.value = _uiState.value.copy(
                    progressText = "Connecting...", statusMessage = "Connecting"
                )
            }
            is FlashProgress.Syncing -> {
                _uiState.value = _uiState.value.copy(
                    progressText = "Syncing bootloader...", statusMessage = "Syncing"
                )
            }
            is FlashProgress.Preparing -> {
                _uiState.value = _uiState.value.copy(
                    progressText = "Preparing flash...", statusMessage = "Preparing"
                )
            }
            is FlashProgress.Writing -> {
                val pct = (progress.percent * 100).toInt()
                _uiState.value = _uiState.value.copy(
                    canCancel = false,
                    progressPercent = progress.percent,
                    progressText = "Writing ${progress.segmentName}: $pct%",
                    statusMessage = "Writing ${progress.segmentName}"
                )
            }
            is FlashProgress.Reading -> {
                val pct = (progress.percent * 100).toInt()
                _uiState.value = _uiState.value.copy(
                    progressPercent = progress.percent,
                    progressText = "Reading: $pct% (${FileUtils.formatSize(progress.bytesRead.toLong())})",
                    statusMessage = "Reading flash"
                )
            }
            is FlashProgress.Verifying -> {
                _uiState.value = _uiState.value.copy(
                    canCancel = false,
                    progressText = "Verifying...", statusMessage = "Verifying"
                )
            }
            is FlashProgress.Complete -> {
                _uiState.value = _uiState.value.copy(
                    progressPercent = 1f,
                    progressText = progress.message,
                    statusMessage = if (progress.success) "Complete" else "Failed"
                )
            }
            is FlashProgress.Error -> {
                logger.error(progress.message)
                _uiState.value = _uiState.value.copy(
                    progressText = "Error: ${progress.message}",
                    statusMessage = "Error"
                )
            }
        }
    }

    private fun readUriToBytes(uri: Uri, maxSize: Int = com.xteink.flasher.flash.FlashConfig.FLASH_SIZE): ByteArray {
        return application.contentResolver.openInputStream(uri)?.use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                if (n == 0) throw IllegalStateException("File provider returned no data")
                require(output.size().toLong() + n <= maxSize) { "Selected file exceeds supported size" }
                output.write(buffer, 0, n)
            }
            output.toByteArray()
        } ?: throw IllegalStateException("Cannot read file: $uri")
    }
}
