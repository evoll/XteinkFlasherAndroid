package com.xteink.flasher.ui.screens

import android.hardware.usb.UsbDevice
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.xteink.flasher.flash.FlashProfile
import com.xteink.flasher.ui.viewmodel.ConnectionState
import com.xteink.flasher.ui.viewmodel.ConnectionViewModel

private val baudOptions = listOf(115200, 230400, 460800, 921600)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectionScreen(
    state: ConnectionState,
    viewModel: ConnectionViewModel,
    isDarkTheme: Boolean,
    onToggleTheme: () -> Unit,
    onConnected: () -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Xteink Flasher") },
                actions = {
                    IconButton(onClick = onToggleTheme) {
                        Icon(
                            if (isDarkTheme) Icons.Default.LightMode else Icons.Default.DarkMode,
                            contentDescription = "Toggle theme"
                        )
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Connection status
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Default.Usb, contentDescription = null)
                    Column {
                        Text("Status: ${state.statusText}", style = MaterialTheme.typography.bodyLarge)
                        state.chipInfo?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }

            // Instructions
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.secondaryContainer
                )
            ) {
                Text(
                    text = "1. Connect your Xteink reader via USB-C OTG\n" +
                           "2. Select USB device (auto detect or manual model)\n" +
                           "3. Exit USB Drive / file transfer mode; Connect requests permission, then enters ROM (no flash writes)",
                    modifier = Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodyMedium
                )
            }

            val canChooseModel = !state.isProbing && (!state.isConnected || state.detectedProfile == null)
            var modelExpanded by remember { mutableStateOf(false) }
            ExposedDropdownMenuBox(
                expanded = modelExpanded,
                onExpandedChange = { if (canChooseModel) modelExpanded = !modelExpanded }
            ) {
                OutlinedTextField(
                    value = state.profile?.title ?: "Auto detect",
                    onValueChange = {},
                    readOnly = true,
                    enabled = canChooseModel,
                    label = { Text("Reader model") },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = modelExpanded) },
                    modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth()
                )
                ExposedDropdownMenu(expanded = modelExpanded, onDismissRequest = { modelExpanded = false }) {
                    if (!state.isConnected) {
                        DropdownMenuItem(text = { Text("Auto detect") }, onClick = {
                            viewModel.selectProfile(null)
                            modelExpanded = false
                        })
                    }
                    FlashProfile.entries.filter { state.detectedChip == null || it.chip == state.detectedChip }.forEach { profile ->
                        DropdownMenuItem(
                            text = { Text("${profile.title} — ${profile.chip.displayName}") },
                            onClick = {
                                viewModel.selectProfile(profile)
                                modelExpanded = false
                            }
                        )
                    }
                }
            }
            if (state.profile?.chip == com.xteink.flasher.flash.EspChip.S3) {
                Text("Confirm firmware is for the exact reader model; auto detection uses I2C hardware and factory prefixes.",
                    style = MaterialTheme.typography.bodySmall)
            }

            var baudExpanded by remember { mutableStateOf(false) }
            ExposedDropdownMenuBox(
                expanded = baudExpanded,
                onExpandedChange = { if (!state.isConnected && !state.isProbing) baudExpanded = !baudExpanded }
            ) {
                OutlinedTextField(
                    value = state.baudRate.toString(),
                    onValueChange = {},
                    readOnly = true,
                    enabled = !state.isConnected && !state.isProbing,
                    label = { Text("Baud rate") },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = baudExpanded) },
                    modifier = Modifier
                        .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                        .fillMaxWidth()
                )
                ExposedDropdownMenu(
                    expanded = baudExpanded,
                    onDismissRequest = { baudExpanded = false }
                ) {
                    baudOptions.forEach { baud ->
                        DropdownMenuItem(
                            text = { Text(baud.toString()) },
                            onClick = {
                                viewModel.setBaudRate(baud)
                                baudExpanded = false
                            }
                        )
                    }
                }
            }

            // Device list
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("USB Devices", style = MaterialTheme.typography.titleMedium)
                IconButton(onClick = { viewModel.refreshDevices() }) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                }
            }

            if (state.devices.isEmpty()) {
                Text(
                    "No compatible USB serial port. Exit USB Drive mode, reconnect via OTG and refresh.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    state.devices.forEach { device ->
                        DeviceItem(
                            device = device,
                            isSelected = state.selectedDevice?.deviceName == device.deviceName,
                            onSelect = { viewModel.selectDevice(device) }
                        )
                    }
                }
            }

            // Error display
            state.error?.let { error ->
                Text(
                    error,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium
                )
            }

            // Action buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { viewModel.requestPermission() },
                    modifier = Modifier.weight(1f),
                    enabled = state.selectedDevice != null && !state.isConnected && !state.isProbing
                ) {
                    Text("Grant Permission")
                }
                Button(
                    onClick = {
                        viewModel.openDevice()
                        if (state.cdcDevice == null) {
                            // Will be updated by state
                        }
                    },
                    modifier = Modifier.weight(1f),
                    enabled = state.selectedDevice != null && !state.isConnected && !state.isProbing
                ) {
                    Text(if (state.isProbing) "Connecting..." else "Connect")
                }
            }

            if (state.isConnected) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onConnected,
                        enabled = state.profile != null,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Continue to Flasher")
                    }
                    OutlinedButton(
                        onClick = { viewModel.disconnect() },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Disconnect")
                    }
                }
            }
        }
    }
}

@Composable
private fun DeviceItem(
    device: UsbDevice,
    isSelected: Boolean,
    onSelect: () -> Unit
) {
    Card(
        onClick = onSelect,
        modifier = Modifier.fillMaxWidth(),
        colors = if (isSelected) CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer
        ) else CardDefaults.cardColors()
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                "${device.manufacturerName ?: "Unknown"} ${device.productName ?: ""}",
                style = MaterialTheme.typography.bodyLarge
            )
            Text(
                "VID:0x${device.vendorId.toString(16).uppercase().padStart(4, '0')} " +
                "PID:0x${device.productId.toString(16).uppercase().padStart(4, '0')} " +
                "| ${device.deviceName}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
