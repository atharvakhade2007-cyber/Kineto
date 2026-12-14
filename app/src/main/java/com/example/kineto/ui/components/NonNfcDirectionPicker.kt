package com.example.kineto.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.kineto.transfer.TransferFlowDirection

private fun arrow(direction: TransferFlowDirection): String = when (direction) {
    TransferFlowDirection.LEFT_TO_RIGHT -> "→"
    TransferFlowDirection.RIGHT_TO_LEFT -> "←"
    TransferFlowDirection.BOTTOM_TO_TOP -> "↑"
    TransferFlowDirection.TOP_TO_BOTTOM -> "↓"
}

/**
 * Lets the sender say where the receiving phone is physically placed, so both screens can
 * play the transfer in the same direction.
 */
@Composable
fun NonNfcDirectionPicker(
    selected: TransferFlowDirection,
    onSelect: (TransferFlowDirection) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = "Send towards",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Medium
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TransferFlowDirection.sendable.forEach { direction ->
                FilterChip(
                    selected = direction == selected,
                    onClick = { onSelect(direction) },
                    label = { Text("${arrow(direction)} ${direction.label}") }
                )
            }
        }
    }
}
