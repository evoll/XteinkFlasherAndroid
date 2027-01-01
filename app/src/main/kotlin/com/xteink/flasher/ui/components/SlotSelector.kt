package com.xteink.flasher.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.xteink.flasher.flash.FlashProfile

@Composable
fun SlotSelector(
    profile: FlashProfile,
    selectedSlot: Int,
    onSlotSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("Slot:", style = MaterialTheme.typography.bodyMedium)

        Row(verticalAlignment = Alignment.CenterVertically) {
            RadioButton(
                selected = selectedSlot == 0,
                onClick = { onSlotSelected(0) },
                enabled = enabled
            )
            Text(
                text = "app0 (0x${profile.slotAddress(0).toString(16).uppercase()})",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(end = 8.dp)
            )
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            RadioButton(
                selected = selectedSlot == 1,
                onClick = { onSlotSelected(1) },
                enabled = enabled
            )
            Text(
                text = "app1 (0x${profile.slotAddress(1).toString(16).uppercase()})",
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}
