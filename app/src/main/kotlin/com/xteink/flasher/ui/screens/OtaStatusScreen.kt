package com.xteink.flasher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.xteink.flasher.ui.components.LogViewer
import com.xteink.flasher.ui.viewmodel.FlashUiState
import com.xteink.flasher.ui.viewmodel.FlashViewModel
import com.xteink.flasher.util.Hex

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OtaStatusScreen(
    state: FlashUiState,
    viewModel: FlashViewModel,
    onBack: () -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("OTA Status") },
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
            Button(
                onClick = { viewModel.readOtaStatus() },
                modifier = Modifier.fillMaxWidth(),
                enabled = !state.isFlashing
            ) {
                Text("Read OTA Status")
            }

            if (state.isFlashing) {
                LinearProgressIndicator(
                    progress = { state.progressPercent },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            state.otaStatus?.let { status ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (status.isErased) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Warning, contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error)
                                Spacer(Modifier.width(8.dp))
                                Text("OTA data erased (no active slot)",
                                    style = MaterialTheme.typography.titleMedium)
                            }
                        } else {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    if (status.activeSlot in 0..1) Icons.Default.CheckCircle
                                    else Icons.Default.Warning,
                                    contentDescription = null,
                                    tint = if (status.activeSlot in 0..1) MaterialTheme.colorScheme.primary
                                           else MaterialTheme.colorScheme.error
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    if (status.activeSlot in 0..1) "Active: app${status.activeSlot}" else "No valid OTA slot",
                                    style = MaterialTheme.typography.titleMedium
                                )
                            }

                            HorizontalDivider()

                            Text("ota_seq: ${Hex.toHex08(status.otaSeq.toInt())} (${status.otaSeq})")
                            Text("CRC stored:   ${Hex.toHex08(status.storedCrc.toInt())}")
                            Text("CRC expected: ${Hex.toHex08(status.expectedCrc.toInt())} " +
                                if (status.crcValid) "[OK]" else "[MISMATCH]")
                            if (status.activeSlot in 0..1) Text("Address: ${Hex.toHex06(state.profile.slotAddress(status.activeSlot))}")
                        }
                    }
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
}
