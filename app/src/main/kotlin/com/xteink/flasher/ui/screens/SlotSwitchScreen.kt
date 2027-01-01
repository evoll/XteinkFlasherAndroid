package com.xteink.flasher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.xteink.flasher.flash.EspChip
import com.xteink.flasher.ui.components.LogViewer
import com.xteink.flasher.ui.components.SlotSelector
import com.xteink.flasher.ui.viewmodel.FlashUiState
import com.xteink.flasher.ui.viewmodel.FlashViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SlotSwitchScreen(
    state: FlashUiState,
    viewModel: FlashViewModel,
    onBack: () -> Unit
) {
    var showConfirm by remember { mutableStateOf(false) }
    var legacyS3Reset by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Switch OTA Slot") },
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
            Card(modifier = Modifier.fillMaxWidth()) {
                Text(
                    "Switch the active OTA slot without flashing new firmware.\n" +
                    "A restart is requested; startup is not confirmed. If the screen stays unchanged, restart with Power.",
                    modifier = Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodyMedium
                )
            }

            SlotSelector(
                profile = state.profile,
                selectedSlot = state.selectedSlot,
                onSlotSelected = { viewModel.setSlot(it) },
                enabled = !state.isFlashing
            )

            if (state.isFlashing) {
                LinearProgressIndicator(
                    progress = { state.progressPercent },
                    modifier = Modifier.fillMaxWidth()
                )
                Text(state.progressText, style = MaterialTheme.typography.bodySmall)
            }

            Button(
                onClick = { legacyS3Reset = false; showConfirm = true },
                modifier = Modifier.fillMaxWidth(),
                enabled = !state.isFlashing
            ) {
                Text("Switch to Slot ${state.selectedSlot}")
            }

            val logEntries by viewModel.logger.entries.collectAsState()
            LogViewer(
                entries = logEntries,
                modifier = Modifier.weight(1f),
                onClear = { viewModel.clearLog() }
            )
        }
    }

    // Confirmation dialog
    if (showConfirm) {
        AlertDialog(
            onDismissRequest = { showConfirm = false },
            title = { Text("Confirm Slot Switch") },
            text = { Column {
                Text("Switch active slot to app${state.selectedSlot}? A restart will be requested.")
                if (state.profile.chip == EspChip.S3) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = legacyS3Reset, onCheckedChange = { legacyS3Reset = it })
                        Text("Compatibility reset (1.1.5) — only if normal restart fails", style = MaterialTheme.typography.bodySmall)
                    }
                }
            } },
            confirmButton = {
                TextButton(onClick = {
                    showConfirm = false
                    viewModel.switchSlot(legacyS3Reset)
                }) {
                    Text("Switch")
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
