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

internal data class PreviewTarget(val uri: Uri, val mimeType: String, val name: String)

/** Metadata read for a file chosen in the system picker before it enters the queue. */
internal data class PickedFile(
    val uri: Uri,
    val name: String,
    val sizeBytes: Long,
    val mimeType: String
)

/** Reads the name, size and type the picker does not hand over directly. */
internal fun describePickedFile(context: Context, uri: Uri): PickedFile {
    var name = uri.lastPathSegment?.substringAfterLast('/') ?: "file"
    var fileSize = 0L
    runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIndex >= 0 && !cursor.isNull(nameIndex)) {
                    cursor.getString(nameIndex)?.let { name = it }
                }
                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                    fileSize = cursor.getLong(sizeIndex)
                }
            }
        }
    }
    val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
        ?.takeIf { it.isNotBlank() && it != "*/*" && !it.endsWith("/*") }
        ?: NearbyFileStore.mimeFor(name)
    return PickedFile(uri = uri, name = name, sizeBytes = fileSize, mimeType = mime)
}

internal fun localName(displayName: String): String =
    displayName.ifBlank { Build.MODEL?.trim().orEmpty().ifBlank { "Android phone" } }

/** Snapshot of everything phone-to-phone sharing needs, for the setup checklist. */
internal class SetupDiagnostics(
    val permissionsOk: Boolean,
    val bluetoothOk: Boolean,
    val locationOk: Boolean,
    val wifiOk: Boolean,
    val playServicesOk: Boolean
)

internal fun diagnosticsFor(context: Context): SetupDiagnostics {
    val bluetooth = runCatching {
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)
            ?.adapter
            ?.isEnabled
    }.getOrNull() ?: false
    val location = runCatching {
        Settings.Secure.getInt(context.contentResolver, Settings.Secure.LOCATION_MODE, 0) != 0
    }.getOrDefault(false)
    val playServices = runCatching {
        context.packageManager.getPackageInfo("com.google.android.gms", 0) != null
    }.getOrDefault(false)
    return SetupDiagnostics(
        permissionsOk = missingNearbyPermissions(context).isEmpty(),
        bluetoothOk = bluetooth,
        locationOk = location,
        wifiOk = wifiOn(context),
        playServicesOk = playServices
    )
}

@Composable
internal fun SetupStatusRow(
    title: String,
    detail: String,
    ok: Boolean,
    actionLabel: String?,
    onAction: (() -> Unit)?
) {
    val grouped = LocalGroupedColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(if (ok) grouped.success else grouped.onPill)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = grouped.onPill)
        }
        if (actionLabel != null && onAction != null) {
            RowAction(text = actionLabel, onClick = onAction)
        }
    }
}

/** A compact monochrome action pill for the pairing strip. */
@Composable
internal fun RowScope.PairingPill(
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val grouped = LocalGroupedColors.current
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .weight(1f)
            .height(44.dp)
            .clip(PillShape)
            .background(grouped.cardSoft)
            .pressBounce(interaction, pressedScale = 0.93f)
            .clickable(
                enabled = enabled,
                interactionSource = interaction,
                indication = null,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (enabled) grouped.ink else grouped.onPill,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** One half of the QR sheet header: My QR or Scan QR. */
@Composable
internal fun RowScope.PairTab(label: String, selected: Boolean, onClick: () -> Unit) {
    val grouped = LocalGroupedColors.current
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .weight(1f)
            .height(44.dp)
            .clip(PillShape)
            .background(if (selected) grouped.brand else grouped.cardSoft)
            .pressBounce(interaction, pressedScale = 0.93f)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) grouped.onBrand else grouped.onPill
        )
    }
}

@Composable
internal fun VisibilityPill(visible: Boolean, onChange: (Boolean) -> Unit) {
    val grouped = LocalGroupedColors.current
    val pulse by rememberInfiniteTransition(label = "visible-pulse").animateFloat(
        initialValue = 0.55f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1700, easing = AppMotion.glide),
            repeatMode = RepeatMode.Reverse
        ),
        label = "visible-dot"
    )
    val dotAlpha = pulse
    val interaction = remember { MutableInteractionSource() }

    Row(
        modifier = Modifier
            .clip(PillShape)
            .background(if (visible) grouped.brand else grouped.cardSoft)
            .pressBounce(interaction, pressedScale = 0.93f)
            .clickable(
                interactionSource = interaction,
                indication = null
            ) { onChange(!visible) }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(
                    if (visible) grouped.onBrand.copy(alpha = dotAlpha) else grouped.onPill
                )
        )
        Text(
            text = if (visible) "Visible" else "Off",
            style = MaterialTheme.typography.labelLarge,
            color = if (visible) grouped.onBrand else grouped.onPill
        )
    }
}

@Composable
internal fun SetupToggle(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val grouped = LocalGroupedColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = grouped.onPill
            )
        }
        com.example.kineto.ui.components.MonoSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange
        )
    }
}

    @Composable
    internal fun TransferRow(transfer: com.example.kineto.nearby.NearbyTransferManager.Transfer) {
    val grouped = LocalGroupedColors.current
    val outgoing = transfer.direction == NearbyTransferManager.Direction.SEND
    val state = when {
        transfer.state == NearbyTransferManager.State.DONE -> if (outgoing) "Sent" else "Received"
        transfer.state == NearbyTransferManager.State.FAILED -> "Failed"
        outgoing -> "Sending"
        else -> "Receiving"
    }
    val stateColor = when (transfer.state) {
        NearbyTransferManager.State.DONE -> grouped.success
        NearbyTransferManager.State.FAILED -> MaterialTheme.colorScheme.error
        else -> grouped.brand
    }

    val context = LocalContext.current
    val openable = transfer.savedUri != null && transfer.state == NearbyTransferManager.State.DONE
    val active = transfer.state == NearbyTransferManager.State.ACTIVE
    val animatedProgress by animateFloatAsState(
        targetValue = transfer.progress.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 220, easing = LinearEasing),
        label = "nearby-transfer-progress"
    )
    val canRetry = transfer.state == NearbyTransferManager.State.FAILED &&
        transfer.direction == NearbyTransferManager.Direction.SEND &&
        transfer.sourceUri != null
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (openable) Modifier.clickable { openSavedFile(context, transfer) }
                else Modifier
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        GlyphTile(
            mimeType = NearbyFileStore.mimeFor(transfer.fileName),
            fileName = transfer.fileName,
            modifier = Modifier.size(34.dp)
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = transfer.fileName,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                TransferArrow(outgoing = outgoing, color = stateColor)
                val liveStats = if (active && transfer.totalBytes > 0L) {
                    val pct = (transfer.progress * 100f).toInt().coerceIn(0, 100)
                    buildString {
                        append(" \u00b7 $pct%")
                        if (transfer.speedBps > 0L) append(" \u00b7 ${TransferFormat.perSecond(transfer.speedBps)}")
                        if (transfer.etaSeconds > 0L) {
                            append(" \u00b7 ETA ${TransferFormat.eta(transfer.etaSeconds)}")
                        } else if (transfer.totalBytes <= 0L || transfer.bytesTransferred < transfer.totalBytes) {
                            append(" \u00b7 ETA Calculating...")
                        }
                    }
                } else {
                    ""
                }
                Text(
                    text = TransferFormat.bytes(transfer.bytesTransferred) +
                        (if (transfer.totalBytes > 0L) " of ${TransferFormat.bytes(transfer.totalBytes)}" else "") +
                        liveStats,
                    style = MaterialTheme.typography.labelSmall.withTabularNumbers(),
                    color = grouped.onPill,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (openable) {
            TextButton(
                onClick = { shareSavedFile(context, transfer) },
                contentPadding = PaddingValues(horizontal = 8.dp)
            ) { Text("Share", style = MaterialTheme.typography.labelMedium) }
        }
        if (active) {
            TextButton(
                onClick = { NearbyTransferManager.cancelActive() },
                contentPadding = PaddingValues(horizontal = 8.dp)
            ) { Text("Cancel", style = MaterialTheme.typography.labelMedium) }
        } else if (canRetry) {
            TextButton(
                onClick = { NearbyTransferManager.retry(context, transfer) },
                contentPadding = PaddingValues(horizontal = 8.dp)
            ) { Text("Retry", style = MaterialTheme.typography.labelMedium) }
        } else {
            Text(
                text = transfer.note ?: state,
                style = MaterialTheme.typography.labelMedium,
                color = if (transfer.note != null) grouped.onPill else stateColor
            )
        }
    }

    // A slim animated bar under the active row, so progress stays visible in the
    // list and not only in the overlay. It disappears when the row is done.
    if (active) {
        val barModifier = Modifier
            .fillMaxWidth()
            .padding(start = 48.dp)
            .height(3.dp)
            .clip(RoundedCornerShape(50))
        if (transfer.totalBytes > 0L) {
            LinearProgressIndicator(
                progress = { animatedProgress },
                modifier = barModifier,
                color = stateColor,
                trackColor = grouped.hairline
            )
        } else {
            LinearProgressIndicator(
                modifier = barModifier,
                color = stateColor,
                trackColor = grouped.hairline
            )
        }
    }
    }
}

/** Sends a received file on to another app through the normal Android share sheet. */