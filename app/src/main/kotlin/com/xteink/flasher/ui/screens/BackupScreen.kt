package com.xteink.flasher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.xteink.flasher.flash.BoundBackup
import com.xteink.flasher.ui.components.FilePickerButton
import com.xteink.flasher.ui.components.FileSaveButton
import com.xteink.flasher.ui.components.LogViewer
import com.xteink.flasher.ui.viewmodel.FlashUiState
import com.xteink.flasher.ui.viewmodel.FlashViewModel
import com.xteink.flasher.util.FileUtils
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupScreen(
    state: FlashUiState,
    viewModel: FlashViewModel,
    mode: String, // "backup" or "restore"
    onBack: () -> Unit
) {
    var showConfirm by remember { mutableStateOf(false) }
    val isBackup = mode == "backup"

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (isBackup) "Backup Flash" else "Restore Flash") },
                navigationIcon = {
                    IconButton(onClick = onBack, enabled = !state.isFlashing) {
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
            Text(state.profile.title + " · " + state.profile.chip.displayName,
                style = MaterialTheme.typography.titleMedium)
            Text("Raw flash: 0x000000–0xFFFFFF (16 MiB)", style = MaterialTheme.typography.bodySmall)
            if (isBackup) {
                // Warning about time
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.Warning, contentDescription = null)
                        Text(
                            "Full backup includes settings and calibration. Keep the file private. The ROM read and verification may take a long time.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = state.deviceBoundBackup, onCheckedChange = viewModel::setDeviceBoundBackup, enabled = !state.isFlashing)
                    Text("Device-bound backup (Android restore). Uncheck for raw BIN.")
                }

                // Output file picker
                val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                FileSaveButton(
                    label = "Choose backup location",
                    suggestedName = "${state.profile.name.lowercase()}_backup_$timestamp.${if (state.deviceBoundBackup) "xtbackup" else "bin"}",
                    onFileCreated = { viewModel.setBackupUri(it) },
                    modifier = Modifier.fillMaxWidth()
                )

                state.backupUri?.let {
                    Text("Backup will be saved to selected location",
                        style = MaterialTheme.typography.bodySmall)
                }

                Button(
                    onClick = { viewModel.backupFlash() },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = state.backupUri != null && !state.isFlashing
                ) {
                    Text("Start Backup")
                }
            } else {
                // Restore mode
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.Warning, contentDescription = null)
                        Text(
                            "This overwrites the entire 16 MiB flash, including unit-specific NVS and calibration. Use a backup of this exact reader.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }

                FilePickerButton(
                    label = "Select .xtbackup or raw .bin file",
                    selectedFileName = state.restoreFileName,
                    onFilePicked = { viewModel.setRestoreFile(it) },
                    modifier = Modifier.fillMaxWidth()
                )

                state.restoreUri?.let {
                    val sizeOk = (state.restoreFileSize == state.profile.flashSize.toLong() || state.restoreFileSize == BoundBackup.FILE_SIZE.toLong())
                    Text(
                        "Size: ${FileUtils.formatSize(state.restoreFileSize)} " +
                            if (sizeOk) "✓" else if (state.restoreFileSize < 0) " (size checked before restore)" else "⚠ Expected raw BIN or device-bound backup",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (sizeOk) MaterialTheme.colorScheme.primary
                               else MaterialTheme.colorScheme.error
                    )
                }

                Button(
                    onClick = { showConfirm = true },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = state.restoreUri != null && (state.restoreFileSize == state.profile.flashSize.toLong() || state.restoreFileSize == BoundBackup.FILE_SIZE.toLong() || state.restoreFileSize < 0) && !state.isFlashing
                ) {
                    Text("Restore Flash")
                }
            }

            // Progress
            if (state.isFlashing) {
                LinearProgressIndicator(
                    progress = { state.progressPercent },
                    modifier = Modifier.fillMaxWidth()
                )
                Text(state.progressText, style = MaterialTheme.typography.bodySmall)
            }

            if (state.isFlashing) {
                OutlinedButton(
                    onClick = { viewModel.cancelFlash() },
                    modifier = Modifier.fillMaxWidth(),
                        enabled = state.canCancel
                ) {
                    Text(if (state.canCancel) "Cancel" else "Keep USB connected")
                }
            }

            val logEntries by viewModel.logger.entries.collectAsState()
            LogViewer(
                entries = logEntries,
                modifier = Modifier.weight(1f),
                onClear = { viewModel.clearLog() }
            )
        }
    }

    // Confirmation dialog for restore
    if (showConfirm && !isBackup) {
        AlertDialog(
            onDismissRequest = { showConfirm = false },
            title = { Text("Confirm Flash Restore") },
            text = { Text("Restore all flash on ${state.profile.title}? Device-bound backups are checked against the reader factory identity. Raw BIN cannot prove its origin: confirm it belongs to this exact reader. Settings and calibration will be overwritten.") },
            confirmButton = {
                TextButton(onClick = {
                    showConfirm = false
                    viewModel.restoreFlash()
                }) {
                    Text("Restore", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showConfirm = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}
