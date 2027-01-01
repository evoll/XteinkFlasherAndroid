package com.xteink.flasher.ui.viewmodel

import android.app.Application
import android.hardware.usb.UsbDevice
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.xteink.flasher.flash.FlashProfile
import com.xteink.flasher.flash.EspChip
import com.xteink.flasher.flash.FlashEngine
import com.xteink.flasher.util.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.xteink.flasher.flash.FlashProgress
import com.xteink.flasher.usb.CdcAcmDevice
import com.xteink.flasher.usb.UsbDeviceWatcher
import com.xteink.flasher.usb.UsbSerialManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class ConnectionState(
    val devices: List<UsbDevice> = emptyList(),
    val selectedDevice: UsbDevice? = null,
    val cdcDevice: CdcAcmDevice? = null,
    val baudRate: Int = 460800,
    val profile: FlashProfile? = null,
    val detectedChip: EspChip? = null,
    val detectedProfile: FlashProfile? = null,
    val isProbing: Boolean = false,
    val isConnected: Boolean = false,
    val chipInfo: String? = null,
    val error: String? = null,
    val statusText: String = "Not connected"
)

class ConnectionViewModel(application: Application) : AndroidViewModel(application) {

    private val usbManager = UsbSerialManager(application)
    val watcher = UsbDeviceWatcher(application)

    private val _state = MutableStateFlow(ConnectionState())
    val state: StateFlow<ConnectionState> = _state.asStateFlow()

    init {
        watcher.register()
        viewModelScope.launch {
            watcher.attachedDevices.collect { devices ->
                val current = _state.value
                val selected = if (current.isConnected || current.isProbing) current.selectedDevice
                    else devices.firstOrNull { it.deviceName == current.selectedDevice?.deviceName }
                        ?: devices.singleOrNull()
                _state.value = current.copy(devices = devices, selectedDevice = selected)
            }
        }
    }

    fun selectDevice(device: UsbDevice) {
        if (_state.value.isProbing || _state.value.isConnected) return
        _state.value = _state.value.copy(
            selectedDevice = device,
            error = null,
            chipInfo = null,
            statusText = "Device selected: ${device.deviceName}"
        )
    }

    fun selectProfile(profile: FlashProfile?) {
        val current = _state.value
        if (current.isProbing || current.detectedProfile != null) return
        if (current.isConnected && (profile == null || profile.chip != current.detectedChip)) return
        _state.value = current.copy(profile = profile)
    }

    fun setBaudRate(baudRate: Int) {
        if (_state.value.isProbing || _state.value.isConnected) return
        _state.value = _state.value.copy(baudRate = baudRate)
    }

    fun requestPermission() {
        val device = _state.value.selectedDevice ?: return
        if (_state.value.isProbing || _state.value.isConnected) return
        _state.value = _state.value.copy(isProbing = true, statusText = "Waiting for Android USB permission...", error = null)
        viewModelScope.launch {
            val granted = try {
                withTimeoutOrNull(60_000) { usbManager.requestPermissionAsync(device) } == true
            } catch (_: Exception) { false }
            if (granted) {
                _state.value = _state.value.copy(
                    statusText = "Permission granted",
                    isProbing = false,
                    error = null
                )
            } else {
                _state.value = _state.value.copy(
                    error = "USB permission denied or timed out",
                    isProbing = false,
                    statusText = "Permission denied"
                )
            }
        }
    }

    fun openDevice() {
        val device = _state.value.selectedDevice ?: return
        if (_state.value.isProbing || _state.value.isConnected) return
        val chosen = _state.value.profile
        val baud = _state.value.baudRate
        _state.value = _state.value.copy(isProbing = true, statusText = "Opening USB connection...", error = null)
        viewModelScope.launch {
            var opened: CdcAcmDevice? = null
            var identifiedChip: EspChip? = null
            try {
                if (!usbManager.hasPermission(device)) {
                    _state.value = _state.value.copy(statusText = "Waiting for Android USB permission...")
                    if (withTimeoutOrNull(60_000) { usbManager.requestPermissionAsync(device) } != true)
                        error("USB permission denied or timed out")
                }
                val connection = usbManager.openDevice(device)
                    ?: error("Failed to open USB device")
                val cdcDevice = CdcAcmDevice(device, connection)
                opened = cdcDevice
                if (!cdcDevice.open()) error("Failed to claim CDC serial interface")
                _state.value = _state.value.copy(
                    statusText = "USB connected; entering ROM bootloader...",
                    chipInfo = "VID:0x${device.vendorId.toString(16).uppercase().padStart(4, '0')} PID:0x${device.productId.toString(16).uppercase().padStart(4, '0')}"
                )
                val result = withContext(Dispatchers.IO) {
                    // Temporary engine is used for read-only identification; its profile is not used.
                    val probe = FlashEngine(cdcDevice, Logger(), baud, chosen ?: FlashProfile.X4)
                    probe.reconnectHandler = usbManager::waitForReenumeration
                    probe.identify { progress ->
                        val status = when (progress) {
                            FlashProgress.Connecting -> "USB connected; entering ROM bootloader..."
                            FlashProgress.Syncing -> "USB connected; synchronizing ROM..."
                            else -> "USB connected; identifying reader hardware..."
                        }
                        _state.value = _state.value.copy(statusText = status)
                    }
                }
                identifiedChip = result.chip
                if (result.conflict) throw IllegalStateException("Conflicting hardware and factory identity")
                if (chosen != null && (chosen.chip != result.chip ||
                            (result.profile != null && result.profile != chosen))) {
                    throw IllegalStateException("Selected model conflicts with the ROM/hardware identification")
                }
                _state.value = _state.value.copy(
                    cdcDevice = cdcDevice,
                    profile = result.profile ?: chosen,
                    detectedChip = result.chip,
                    detectedProfile = result.profile,
                    isConnected = true,
                    isProbing = false,
                    chipInfo = result.chip.displayName + (result.prefix?.let { " | Factory prefix: $it" } ?: "") + " | " + result.evidence,
                    statusText = if (result.profile != null) "Model detected (hardware/factory evidence)"
                        else if (chosen != null) "Chip verified; model manually selected"
                        else "Chip verified; choose your exact model",
                    error = null
                )
            } catch (e: Exception) {
                withContext(Dispatchers.IO + NonCancellable) {
                    try { opened?.let { FlashEngine(it, Logger(), baud).releaseReadOnlySession(identifiedChip) } } catch (_: Exception) {}
                    try { opened?.close() } catch (_: Exception) {}
                }
                _state.value = _state.value.copy(
                    cdcDevice = null, isConnected = false, isProbing = false,
                    selectedDevice = usbManager.getCdcDevices().singleOrNull(),
                    error = "${_state.value.statusText}: ${e.message ?: "Connection/identification failed"}",
                    statusText = "Connection/identification failed"
                )
                watcher.refreshDeviceList()
            }
        }
    }

    fun disconnect() {
        val current = _state.value
        if (current.isProbing) return
        _state.value = ConnectionState(
            devices = usbManager.getCdcDevices(), baudRate = current.baudRate,
            isProbing = true, statusText = "Closing USB session..."
        )
        viewModelScope.launch {
            withContext(Dispatchers.IO + NonCancellable) {
                current.cdcDevice?.let {
                    try { FlashEngine(it, Logger(), current.baudRate).releaseReadOnlySession(current.detectedChip) }
                    catch (_: Exception) { it.close() }
                }
            }
            val devices = usbManager.getCdcDevices()
            _state.value = ConnectionState(devices = devices, selectedDevice = devices.singleOrNull(),
                baudRate = current.baudRate, statusText = "Disconnected")
        }
    }

    fun refreshDevices() {
        watcher.refreshDeviceList()
    }

    override fun onCleared() {
        watcher.unregister()
        _state.value.cdcDevice?.close()
        super.onCleared()
    }
}
