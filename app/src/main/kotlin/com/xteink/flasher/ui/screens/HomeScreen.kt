package com.xteink.flasher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp

data class FlashMode(
    val title: String,
    val description: String,
    val icon: ImageVector,
    val route: String
)

val flashModes = listOf(
    FlashMode("Flash Firmware", "Write .bin to an OTA slot", Icons.Default.Upload, "flash"),
    FlashMode("Full Recovery", "Bootloader + partitions + firmware", Icons.Default.Build, "full_flash"),
    FlashMode("Switch Slot", "Change active OTA slot", Icons.Default.SwapHoriz, "slot_switch"),
    FlashMode("OTA Status", "Read current slot and CRC", Icons.Default.Info, "ota_status"),
    FlashMode("Backup Flash", "Dump entire 16MB flash", Icons.Default.Download, "backup"),
    FlashMode("Restore Flash", "Write from backup image", Icons.Default.Restore, "restore")
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    chipInfo: String?,
    isDarkTheme: Boolean,
    onToggleTheme: () -> Unit,
    onNavigate: (String) -> Unit,
    onDisconnect: () -> Unit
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
                    IconButton(onClick = onDisconnect) {
                        Icon(Icons.Default.PowerSettingsNew, contentDescription = "Disconnect")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
        ) {
            // Connection status
            if (chipInfo != null) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            "Connected: $chipInfo",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            }

            // Mode grid
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(flashModes) { mode ->
                    Card(
                        onClick = { onNavigate(mode.route) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                mode.icon,
                                contentDescription = null,
                                modifier = Modifier.size(40.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Column {
                                Text(mode.title, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    mode.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
