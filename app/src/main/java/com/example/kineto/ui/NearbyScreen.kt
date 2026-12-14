package com.example.kineto.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.kineto.nearby.NearbyViewModel

/**
 * The confirmation for a transfer that was not started by a tap (the receiver has not
 * turned on "Always accept"). The four digits must match on both phones.
 */
@Composable
fun NearbyIncomingDialog(viewModel: NearbyViewModel) {
    val context = LocalContext.current
    val incoming by viewModel.incoming.collectAsState()
    val request = incoming ?: return

    AlertDialog(
        onDismissRequest = { viewModel.reject(context, request) },
        title = { Text("Incoming transfer") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("${request.deviceName} wants to send you files.")
                Text(
                    text = request.authCode,
                    fontSize = 30.sp,
                    letterSpacing = 6.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "Both phones show the same code. Only accept if they match.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { viewModel.accept(context, request) }) { Text("Accept") }
        },
        dismissButton = {
            TextButton(onClick = { viewModel.reject(context, request) }) { Text("Reject") }
        }
    )
}

