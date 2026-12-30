package com.example.kineto.ui

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.example.kineto.discovery.VisibilityTileService
import com.example.kineto.model.QueueRules
import com.example.kineto.model.QueuedItem
import com.example.kineto.nearby.NearbyFileStore
import com.example.kineto.nearby.NearbyTransferManager
import com.example.kineto.nearby.NearbyViewModel
import com.example.kineto.network.LanDiscovery
import com.example.kineto.network.LanInbox
import com.example.kineto.network.LanPeer
import com.example.kineto.network.NetworkMonitor
import com.example.kineto.nfc.NfcTapHandshakeManager
import com.example.kineto.nfc.TapShareActivity
import com.example.kineto.prefs.AppPreferences
import com.example.kineto.repository.FolderZip
import com.example.kineto.transfer.PortalWarp
import com.example.kineto.transfer.TransferFlowDirection
import com.example.kineto.transfer.TransferFormat
import com.example.kineto.widget.KinetoWidgetProvider
import com.example.kineto.widget.KinetoWidgetState
import com.example.kineto.ui.components.AppleRow
import com.example.kineto.ui.components.FilePreviewDialog
import com.example.kineto.ui.components.DeviceRadar
import com.example.kineto.ui.components.FileChip
import com.example.kineto.ui.components.GlyphTile
import com.example.kineto.ui.components.GroupSection
import com.example.kineto.ui.components.GroupedCard
import com.example.kineto.ui.components.GroupedSurface
import com.example.kineto.ui.components.Hairline
import com.example.kineto.ui.components.PillButton
import com.example.kineto.ui.components.QrPair
import com.example.kineto.ui.components.RowAction
import com.example.kineto.ui.components.pressBounce
import com.example.kineto.ui.components.QrScannerView
import com.example.kineto.ui.components.TransferArrow
import com.example.kineto.ui.theme.AppMotion
import com.example.kineto.ui.theme.DarkCanvas
import com.example.kineto.ui.theme.DarkInk
import com.example.kineto.ui.theme.LightCanvas
import com.example.kineto.ui.theme.LocalGroupedColors
import com.example.kineto.ui.theme.PillShape
import com.example.kineto.ui.theme.withTabularNumbers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal fun shareSavedFile(context: Context, transfer: NearbyTransferManager.Transfer) {
    val uri = transfer.savedUri ?: return
    val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
        ?: NearbyFileStore.mimeFor(transfer.fileName)
    val intent = Intent(Intent.ACTION_SEND)
        .setType(mime)
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    runCatching {
        context.startActivity(Intent.createChooser(intent, "Share ${transfer.fileName}"))
    }
}

/** Opens a finished transfer in whatever app handles its type. */
internal fun openSavedFile(
    context: Context,
    transfer: NearbyTransferManager.Transfer
) {
    val uri = transfer.savedUri ?: return
    if (uri.scheme != "content") {
        NearbyTransferManager.showMessage("Open ${transfer.fileName} from Downloads/Kineto.")
        return
    }
    val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
        ?: NearbyFileStore.mimeFor(transfer.fileName)
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, mime)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    val opened = runCatching { context.startActivity(intent) }.isSuccess
    if (!opened) {
        NearbyTransferManager.showMessage("No app can open ${transfer.fileName}.")
    }
}

/**
 * Global one-tap trust prompt (no PIN). Drawn above every tab for an unknown phone offer
 * or a PC browser asking to connect. Closes itself after 60 seconds (counts as Decline).
 */
@Composable
internal fun TrustPromptDialog() {
    val context = LocalContext.current
    val grouped = LocalGroupedColors.current
    val prompt = LanInbox.trustPrompt.collectAsState().value ?: return
    LaunchedEffect(prompt.id, prompt.expiresAt) {
        val remaining = prompt.expiresAt - System.currentTimeMillis()
        if (remaining > 0L) delay(remaining + 40L)
        LanInbox.expireStale()
    }

    fun answer(choice: LanInbox.TrustChoice) {
        LanInbox.answerTrust(context, prompt.id, choice)
        if (choice != LanInbox.TrustChoice.DECLINE) {
            // Manual accept must open the receive animation too, exactly like an
            // auto-accepted offer does on the server side.
            NearbyTransferManager.beginLanReceive(
                deviceName = prompt.deviceName,
                fileCount = prompt.fileCount,
                totalBytes = prompt.totalBytes,
                correlationId = prompt.correlationId.takeIf { it.isNotBlank() }
            )
        }
    }

    AlertDialog(
        onDismissRequest = { answer(LanInbox.TrustChoice.DECLINE) },
        title = { Text("Incoming over Wi-Fi") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "${prompt.deviceName} wants to send " +
                        if (prompt.fileCount == 1) "1 file." else "${prompt.fileCount} files."
                )
                Text(
                    text = "Always trust skips this prompt next time. This closes by itself in 60 seconds.",
                    style = MaterialTheme.typography.bodySmall,
                    color = grouped.onPill
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { answer(LanInbox.TrustChoice.ALWAYS) }) {
                Text("Always trust")
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { answer(LanInbox.TrustChoice.DECLINE) }) {
                    Text("Decline")
                }
                TextButton(onClick = { answer(LanInbox.TrustChoice.ONCE) }) {
                    Text("Accept once")
                }
            }
        }
    )
}

/**
 * Quiet monochrome prompt shown when the HTTPS certificate was regenerated, so the
 * user can compare the new SHA-256 fingerprint with the one the PC browser shows.
 */
@Composable
internal fun CertRotationDialog() {
    val context = LocalContext.current
    val grouped = LocalGroupedColors.current
    val show by AppPreferences.certRotatedNotice.collectAsState()
    if (!show) return
    val fingerprint by AppPreferences.certFingerprint.collectAsState()
    AlertDialog(
        onDismissRequest = { AppPreferences.setCertRotatedNotice(context, false) },
        title = { Text("HTTPS certificate updated") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("The phone made a new certificate, so the fingerprint changed.")
                if (fingerprint.isNotBlank()) {
                    Text(
                        text = fingerprint,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = grouped.onPill,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = "Check that the Browser shows the same fingerprint.",
                    style = MaterialTheme.typography.bodySmall,
                    color = grouped.onPill
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { AppPreferences.setCertRotatedNotice(context, false) }) {
                Text("Got it")
            }
        }
    )
}

