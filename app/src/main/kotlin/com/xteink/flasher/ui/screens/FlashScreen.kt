package com.xteink.flasher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.xteink.flasher.ui.components.FilePickerButton
import com.xteink.flasher.flash.EspChip
import com.xteink.flasher.flash.S3BootMode
import com.xteink.flasher.ui.components.LogViewer
import com.xteink.flasher.ui.components.SlotSelector
import com.xteink.flasher.ui.viewmodel.FlashUiState
import com.xteink.flasher.ui.viewmodel.FlashViewModel
import com.xteink.flasher.util.FileUtils

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FlashScreen(
    state: FlashUiState,
    viewModel: FlashViewModel,
    isFullMode: Boolean,
    onBack: () -> Unit
) {
    var confirmFlash by remember { mutableStateOf(false) }
    var s3BootMode by remember { mutableStateOf(S3BootMode.MANUAL_POWER) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (isFullMode) "Full Recovery Flash" else "Flash Firmware") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("Target: ${state.profile.title} (${state.profile.chip.displayName})", style = MaterialTheme.typography.titleSmall)
            // App binary picker
            FilePickerButton(
                label = "Select app .bin file",
                selectedFileName = state.appFileName,
                onFilePicked = { viewModel.setAppFile(it) },
                modifier = Modifier.fillMaxWidth()
            )

            state.appFileUri?.let {
                val sizeOk = (state.appFileSize < 0 || state.appFileSize in 24L..state.profile.appSlotSize.toLong())
                Text(
                    "Size: ${FileUtils.formatSize(state.appFileSize)} " +
                        if (state.appFileSize < 0) "(checked before writing)" else if (sizeOk) "✓" else "✗ Invalid size (limit: ${FileUtils.formatSize(state.profile.appSlotSize.toLong())})",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (sizeOk) MaterialTheme.colorScheme.primary
                           else MaterialTheme.colorScheme.error
                )
            }

            // Full mode: bootloader + partitions pickers
            if (isFullMode) {
                HorizontalDivider()
                Text("Support files:", style = MaterialTheme.typography.titleSmall)

                FilePickerButton(
                    label = "bootloader.bin",
                    selectedFileName = state.bootloaderName,
                    onFilePicked = { viewModel.setBootloaderFile(it) },
                    modifier = Modifier.fillMaxWidth()
                )

                FilePickerButton(
                    label = "partitions.bin",
                    selectedFileName = state.partitionsName,
                    onFilePicked = { viewModel.setPartitionsFile(it) },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // Slot selector
            HorizontalDivider()
            SlotSelector(
                profile = state.profile,
                selectedSlot = state.selectedSlot,
                onSlotSelected = { viewModel.setSlot(it) },
                enabled = !state.isFlashing
            )

            // Progress
            if (state.isFlashing) {
                LinearProgressIndicator(
                    progress = { state.progressPercent },
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    state.progressText,
                    style = MaterialTheme.typography.bodySmall
                )
            }

            // Action buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val canFlash = state.appFileUri != null && (state.appFileSize < 0 || state.appFileSize in 24L..state.profile.appSlotSize.toLong()) && !state.isFlashing &&
                    (!isFullMode || (state.bootloaderUri != null && state.partitionsUri != null))

                Button(
                    onClick = {
                        s3BootMode = S3BootMode.MANUAL_POWER
                        confirmFlash = true
                    },
                    modifier = Modifier.weight(1f),
                    enabled = canFlash
                ) {
                    Text("Flash")
                }

                if (state.isFlashing) {
                    OutlinedButton(
                        onClick = { viewModel.cancelFlash() },
                        modifier = Modifier.weight(1f),
                        enabled = state.canCancel
                    ) {
                        Text(if (state.canCancel) "Cancel" else "Keep USB connected")
                    }
                }
            }

            // Log viewer
            val logEntries by viewModel.logger.entries.collectAsState()
            LogViewer(
                entries = logEntries,
                modifier = Modifier.weight(1f),
                onClear = { viewModel.clearLog() }
            )
        }
    }
    if (confirmFlash) {
        AlertDialog(
            onDismissRequest = { confirmFlash = false },
            title = { Text("Confirm firmware write") },
            text = { Column { Text("Target: ${state.profile.title}. Confirm the firmware is intended for this exact model. " +
                if (isFullMode) "Recovery overwrites bootloader, partition table and both OTA slots." else "Selected slot: app${state.selectedSlot}. It will be activated after verification. Prefer the inactive slot; overwriting the running slot can prevent boot if interrupted.")
                if (state.profile.chip == EspChip.S3) {
                    Text("After verification:", style = MaterialTheme.typography.labelMedium)
                    S3BootMode.entries.forEach { mode ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = s3BootMode == mode, onClick = { s3BootMode = mode })
                            Text(mode.label, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            } },
            confirmButton = { TextButton(onClick = {
                confirmFlash = false
                if (isFullMode) viewModel.flashFull(s3BootMode) else viewModel.flashAppOnly(s3BootMode)
            }) { Text("Flash") } },
            dismissButton = { TextButton(onClick = { confirmFlash = false }) { Text("Cancel") } }
        )
    }
}
