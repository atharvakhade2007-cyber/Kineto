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
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.example.kineto.clipboard.CaptureResult
import com.example.kineto.clipboard.ClipboardHandoff
import com.example.kineto.discovery.VisibilityTileService
import com.example.kineto.model.QueuedItem
import com.example.kineto.nearby.NearbyFileStore
import com.example.kineto.nearby.NearbyTransferManager
import com.example.kineto.nearby.NearbyViewModel
import com.example.kineto.network.LanDiscovery
import com.example.kineto.network.LanInbox
import com.example.kineto.network.LanPeer
import com.example.kineto.network.NetworkMonitor
import com.example.kineto.nfc.NfcTapHandshakeManager
import com.example.kineto.prefs.AppPreferences
import com.example.kineto.repository.FolderZip
import com.example.kineto.transfer.TransferFlowDirection
import com.example.kineto.ui.components.AddFileTile
import com.example.kineto.ui.components.FilePreviewDialog
import com.example.kineto.ui.components.DeviceRadar
import com.example.kineto.ui.components.FileChip
import com.example.kineto.ui.components.GlyphTile
import com.example.kineto.ui.components.GroupedCard
import com.example.kineto.ui.components.GroupedSurface
import com.example.kineto.ui.components.QrPair
import com.example.kineto.ui.components.SectionLabel
import com.example.kineto.ui.components.TransferArrow
import com.example.kineto.ui.theme.AppMotion
import com.example.kineto.ui.theme.LocalGroupedColors
import com.example.kineto.ui.theme.PillShape
import com.example.kineto.ui.theme.withTabularNumbers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Short age for the Clipboard card, e.g. "2 min ago". */
private fun clipboardAge(at: Long): String {
    val seconds = ((System.currentTimeMillis() - at) / 1000L).coerceAtLeast(0L)
    return when {
        seconds < 45 -> "just now"
        seconds < 3600 -> "${(seconds / 60).coerceAtLeast(1)} min ago"
        seconds < 86_400 -> "${seconds / 3600} hours ago"
        else -> "${seconds / 86_400} days ago"
    }
}

internal fun wifiOn(context: Context): Boolean {
    val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        ?: return false
    val network = manager.activeNetwork
    if (network == null) return false
    val caps = manager.getNetworkCapabilities(network) ?: return false
    return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        || caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
}

internal fun nearbyPermissions(): List<String> {
    val permissions = mutableListOf<String>()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        permissions += Manifest.permission.NEARBY_WIFI_DEVICES
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        permissions += Manifest.permission.BLUETOOTH_SCAN
        permissions += Manifest.permission.BLUETOOTH_ADVERTISE
        permissions += Manifest.permission.BLUETOOTH_CONNECT
    } else {
        permissions += Manifest.permission.ACCESS_FINE_LOCATION
    }
    return permissions
}

internal fun missingNearbyPermissions(context: Context): List<String> =
    nearbyPermissions().filter {
        ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
    }

/**
 * One surface for phone-to-phone sharing, in the AirDrop shape: who you are, where the
 * other phone is, what you are sending, and who is nearby. The old Send/Receive tabs are
 * gone; receiving is the visibility pill, everything else is a sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NearbyHome(
    viewModel: NearbyViewModel,
    queuedFiles: List<QueuedItem>,
    modifier: Modifier = Modifier,
    onRemoveQueued: (String) -> Unit = {},
    onAddFile: (Uri, String, Long, String) -> Unit = { _, _, _, _ -> }
) {
    val context = LocalContext.current
    val grouped = LocalGroupedColors.current

    val devices by viewModel.devices.collectAsState()
    val lanPeers by viewModel.lanPeers.collectAsState()
    val transfers by viewModel.transfers.collectAsState()
    val visible by viewModel.isAdvertising.collectAsState()
    val connected by viewModel.connectedDevice.collectAsState()
    val searching by viewModel.isDiscovering.collectAsState()
    val message by viewModel.message.collectAsState()
    val autoAccept by viewModel.autoAccept.collectAsState()
    val animationOverApps by AppPreferences.overlayAnimation.collectAsState()
    val displayName by viewModel.displayName.collectAsState()
    val trustedPeers by viewModel.trustedPeers.collectAsState()
    val autoHideVisible by viewModel.autoHideVisible.collectAsState()
    val skipIdentical by viewModel.skipIdenticalFiles.collectAsState()
    val recentPeers by viewModel.recentPeers.collectAsState()
    val offer by LanInbox.offer.collectAsState()
    val clipboardText by ClipboardHandoff.text.collectAsState()
    val clipboardAt by ClipboardHandoff.at.collectAsState()
    val clipboardTruncated by ClipboardHandoff.truncated.collectAsState()
    val serverRunning by viewModel.serverRunning.collectAsState()
    // One-line answer after the user presses Send to PC.
    var clipboardNote by remember { mutableStateOf<String?>(null) }

    val scope = rememberCoroutineScope()
    // Files picked for this send only. Saved so a rotation does not lose the list.
    var picked by rememberSaveable(stateSaver = pickedSaver) {
        mutableStateOf<List<PickedFile>>(emptyList())
    }
    var choosingDevice by remember { mutableStateOf(false) }
    var pendingAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var nfcListening by remember { mutableStateOf(false) }
    var previewFile by remember { mutableStateOf<PreviewTarget?>(null) }
    var showPairQr by remember { mutableStateOf(false) }
    // One button opens the picker. The menu picks between files and a whole folder,
    // so there is no second row of buttons.
    var pickMenu by remember { mutableStateOf(false) }
    var captureUri by remember { mutableStateOf<Uri?>(null) }
    // The address this phone answers on, shown inside its own pairing code.
    val pairHost = remember(context) {
        runCatching {
            NetworkMonitor(context.applicationContext).currentStatus().ipAddress
        }.getOrNull()
    }
    var showSetup by remember { mutableStateOf(false) }
    var showNameEditor by remember { mutableStateOf(false) }
    var nameDraft by remember { mutableStateOf("") }

    // The setup sheet polls the radio/permission state so a row turns green as soon as
    // the user comes back from a system settings screen.
    var setupTick by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) { AppPreferences.ensureLoaded(context) }
    LaunchedEffect(showSetup) {
        while (showSetup) {
            delay(1200)
            setupTick++
        }
    }

    val listState = rememberLazyListState()
    LaunchedEffect(choosingDevice) {
        // Bring the radar into view instead of leaving it below the fold.
        if (choosingDevice) listState.animateScrollToItem(2)
    }

    val direction = AppPreferences.flowDirection.value
    // Only files that still need to be sent are candidates. Already sent or received
    // entries stay in the PC list but must not be re-sent by accident.
    val sendableFiles = queuedFiles.filter { it.status == QueuedItem.STATUS_QUEUED }
    val shareUris: List<Uri> = if (picked.isNotEmpty()) {
        picked.map { it.uri }
    } else {
        sendableFiles.map { it.contentUri }
    }
    val nfcAvailable = NfcTapHandshakeManager.isAvailable(context)

    // BluetoothAdapter.isEnabled() throws SecurityException on Android 12+ until
    // BLUETOOTH_CONNECT is granted, so this must never be called unguarded from
    // composition or a click handler that runs before the permission prompt.
    fun bluetoothOn(): Boolean = runCatching {
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)
            ?.adapter
            ?.isEnabled
    }.getOrNull() ?: false

    val bluetoothLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val action = pendingAction
        pendingAction = null
        if (result.resultCode == Activity.RESULT_OK) {
            action?.invoke()
        } else {
            viewModel.showMessage("Bluetooth must be on to use Nearby sharing.")
        }
    }

    val locationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val action = pendingAction
        pendingAction = null
        if (grants.isNotEmpty() && grants.values.all { it }) {
            action?.invoke()
        } else {
            viewModel.showMessage("Location is required for Nearby sharing on this phone.")
        }
    }

    /**
     * Wi-Fi is the default radio for phone-to-phone sharing. If Wi-Fi is on, Nearby
     * may use it too, so this path is allowed first. Only when Wi-Fi is off do we ask
     * the user to either turn Wi-Fi on or enable Bluetooth + Location so Nearby can take
     * over as the fallback transport.
     */
    fun withRadio(action: () -> Unit) {
        // Wi-Fi is preferred, but Nearby still needs Bluetooth to advertise and find the
        // other phone. Wi-Fi alone is not enough, so never skip the Bluetooth prompt.
        if (!wifiOn(context)) {
            viewModel.showMessage(
                "Wi-Fi is off. Nearby still works, but turn on Wi-Fi for the fastest phone-to-phone link."
            )
        }
        if (bluetoothOn()) {
            action()
            return
        }
        pendingAction = action
        bluetoothLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
    }

    val permissionsAndRadioLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val granted = grants.isNotEmpty() && grants.values.all { it }
        pendingAction?.let { action ->
            pendingAction = null
            if (granted) {
                withRadio(action)
            } else {
                viewModel.showMessage("Nearby permissions are required to find other phones.")
            }
        } ?: run {
            if (!granted) {
                viewModel.showMessage("Nearby permissions are required to find other phones.")
            }
        }
    }

    fun withPermissions(action: () -> Unit) {
        val missing = missingNearbyPermissions(context)
        if (missing.isEmpty()) {
            withRadio(action)
        } else {
            pendingAction = action
            permissionsAndRadioLauncher.launch(missing.toTypedArray())
        }
    }

    fun beginShare() {
        if (shareUris.isEmpty()) {
            viewModel.showMessage("Choose at least one file first.")
            return
        }
        choosingDevice = true
        withPermissions {
            viewModel.startSearch(context)
        }
        // Keep the selection until a device is picked. Clearing it here made the
        // device list send an empty URI list.
    }

    @Suppress("UNCHECKED_CAST")
    fun startNfcTap() {
        val activity = context as? Activity
        if (activity == null) {
            viewModel.showMessage("NFC tap needs the app open on screen.")
            return
        }
        if (!NfcTapHandshakeManager.isEnabled(context)) {
            viewModel.showMessage("Turn NFC on to share by tap.")
            return
        }
        if (shareUris.isEmpty()) {
            viewModel.showMessage("Choose files first, then tap the phones together.")
            return
        }
        if (!wifiOn(context) && !bluetoothOn()) {
            viewModel.showMessage("Turn on Wi-Fi, or enable Bluetooth, before tapping to share.")
            return
        }
        val started = NfcTapHandshakeManager.startReader(
            activity = activity,
            onName = { name ->
                nfcListening = false
                NfcTapHandshakeManager.stopReader(activity)
                viewModel.connectFromTap(context, name, direction, shareUris)
            },
            onNothing = {
                // Not a Kineto phone, or that phone is not receiving. Keep the reader
                // armed and show nothing: a stray tag must not disturb the sender.
            }
        )
        nfcListening = started
        viewModel.showMessage(
            if (started) "Hold the two phones back to back." else "Could not start NFC reading."
        )
    }

    DisposableEffect(Unit) {
        onDispose { (context as? Activity)?.let { NfcTapHandshakeManager.stopReader(it) } }
    }

    val pickLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            // Add to the rail and stay here, so the list can be checked and edited
            // before any phone is chosen.
            scope.launch {
                val described = withContext(Dispatchers.IO) {
                    uris.map { describePickedFile(context, it) }
                }
                val known = picked.map { it.uri }.toSet()
                picked = picked + described.filterNot { it.uri in known }
            }
        }
    }

    // A whole folder becomes one .zip item, built off the main thread.
    val folderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { tree ->
        if (tree == null) return@rememberLauncherForActivityResult
        scope.launch {
            viewModel.showMessage("Packing the folder…")
            val zipped = withContext(Dispatchers.IO) { FolderZip.zip(context, tree) }
            if (zipped == null) {
                viewModel.showMessage("Could not read that folder.")
            } else {
                onAddFile(zipped.uri, zipped.name, zipped.size, "application/zip")
                viewModel.showMessage("${zipped.name} is ready to send.")
            }
        }
    }

    // Reading a pairing code takes one photo with the system camera app.
    val scanLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { ok ->
        val photo = captureUri
        captureUri = null
        if (!ok || photo == null) return@rememberLauncherForActivityResult
        scope.launch {
            val peer = withContext(Dispatchers.IO) { QrPair.decode(context, photo) }
            when {
                peer == null -> viewModel.showMessage("That photo has no Kineto pairing code.")
                shareUris.isEmpty() -> viewModel.showMessage("Choose files first, then scan.")
                else -> {
                    viewModel.showMessage("Sending to ${peer.name} over Wi-Fi…")
                    viewModel.sendToLan(context, peer, shareUris, direction)
                    picked = emptyList()
                }
            }
        }
    }

    fun scanPairCode() {
        val dir = java.io.File(context.cacheDir, "pair")
        if (!dir.exists()) dir.mkdirs()
        val file = java.io.File(dir, "scan.jpg")
        file.delete()
        val uri = runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        }.getOrNull()
        if (uri == null) {
            viewModel.showMessage("Could not open the camera.")
            return
        }
        captureUri = uri
        scanLauncher.launch(uri)
    }

    Column(modifier = modifier) {
        Text(
            text = when {
                connected != null -> "Connected to $connected"
                visible -> "Receiving is on"
                else -> "Not discoverable"
            },
            style = MaterialTheme.typography.bodySmall,
            color = if (visible) grouped.brand else grouped.onPill,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 2.dp)
        )

        Text(
            text = if (wifiOn(context)) {
                "Wi-Fi is on. Files travel over the local network; Bluetooth only finds the other phone."
            } else if (bluetoothOn()) {
                "Wi-Fi is off. Nearby can still work with Bluetooth, but turn on Wi-Fi for faster transfers."
            } else {
                "Turn on Wi-Fi to share. Bluetooth is needed to find the other phone."
            },
            style = MaterialTheme.typography.bodySmall,
            color = grouped.onPill,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
        )

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                GroupedCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            SectionLabel("This phone")
                            Text(
                                text = localName(displayName),
                                style = MaterialTheme.typography.titleLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (visible) {
                                    "Other Kineto phones can find you"
                                } else {
                                    "Turn on so someone can send you files"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = grouped.onPill
                            )
                        }
                        VisibilityPill(
                            visible = visible,
                            onChange = { enabled ->
                                if (enabled) {
                                    withPermissions { viewModel.setVisible(context, true) }
                                } else {
                                    viewModel.setVisible(context, false)
                                }
                            }
                        )
                    }

                    HorizontalDivider(color = grouped.hairline)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text("Share with a code", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = if (pairHost == null) {
                                    "Join Wi-Fi to make your code"
                                } else {
                                    "Scan the other phone's code, or show your own"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = grouped.onPill
                            )
                        }
                        TextButton(onClick = { scanPairCode() }) { Text("Scan QR") }
                        TextButton(
                            onClick = { showPairQr = true },
                            enabled = pairHost != null
                        ) { Text("My QR") }
                    }

                    HorizontalDivider(color = grouped.hairline)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text("No shared Wi-Fi?", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = "Turn on a hotspot on one phone and join it on the other. " +
                                    "Files then travel directly, with no router.",
                                style = MaterialTheme.typography.bodySmall,
                                color = grouped.onPill
                            )
                        }
                        TextButton(onClick = {
                            NetworkMonitor(context.applicationContext).openTetheringSettings()
                        }) { Text("Hotspot") }
                    }

                    if (nfcAvailable) {
                        HorizontalDivider(color = grouped.hairline)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text("Tap phones to share", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    text = if (nfcListening) {
                                        "Waiting for the other phone…"
                                    } else {
                                        "Hold them back to back — tap intro, then share over Wi-Fi or Nearby"
                                    },
                                    modifier = Modifier,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = grouped.onPill
                                )
                            }
                            TextButton(onClick = { startNfcTap() }) {
                                Text(if (nfcListening) "Waiting…" else "Arm")
                            }
                        }
                    }
                }
            }

            item {
                GroupedCard {
                    SectionLabel("Clipboard")
                    Text(
                        text = if (clipboardText.isBlank()) {
                            "Nothing sent yet. Copy text in any app, then tap Send to PC."
                        } else {
                            clipboardText
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        color = if (clipboardText.isBlank()) grouped.onPill else Color.Unspecified
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = when {
                                    !serverRunning -> "Start the PC link first."
                                    clipboardAt > 0L ->
                                        "Ready on the PC page · ${clipboardAge(clipboardAt)}"
                                    else -> "The PC page shows this text after you send it."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = grouped.onPill
                            )
                            if (clipboardTruncated) {
                                Text(
                                    text = "Long text was cut to 64 KB.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = grouped.onPill
                                )
                            }
                            clipboardNote?.let { note ->
                                Text(
                                    text = note,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = grouped.brand
                                )
                            }
                        }
                        TextButton(
                            onClick = {
                                clipboardNote = when (
                                    ClipboardHandoff.capture(context, explicit = true)
                                ) {
                                    CaptureResult.NEW -> "Ready on the PC page."
                                    CaptureResult.UNCHANGED ->
                                        "This text is already on the PC page."
                                    CaptureResult.EMPTY -> "There is no text in the clipboard."
                                    CaptureResult.SKIPPED ->
                                        "This text is private. Copy it again, then send."
                                    CaptureResult.UNAVAILABLE -> "The clipboard is not ready yet."
                                }
                            },
                            enabled = serverRunning
                        ) { Text("Send to PC") }
                    }
                    Text(
                        text = "Android lets Kineto read the clipboard only while the app is open.",
                        style = MaterialTheme.typography.bodySmall,
                        color = grouped.onPill
                    )
                }
            }

            item {
                GroupedCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Files",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.weight(1f)
                        )
                        Box {
                            TextButton(onClick = { pickMenu = true }) { Text("Choose") }
                            DropdownMenu(
                                expanded = pickMenu,
                                onDismissRequest = { pickMenu = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Files") },
                                    onClick = {
                                        pickMenu = false
                                        pickLauncher.launch(arrayOf("*/*"))
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Folder (sent as one .zip)") },
                                    onClick = {
                                        pickMenu = false
                                        folderLauncher.launch(null)
                                    }
                                )
                            }
                        }
                    }

                    if (picked.isEmpty() && sendableFiles.isEmpty()) {
                        Text(
                            text = "Nothing queued yet. Pick files or a whole folder.",
                            style = MaterialTheme.typography.bodySmall,
                            color = grouped.onPill
                        )
                    } else {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(picked, key = { it.uri.toString() }) { file ->
                                FileChip(
                                    fileName = file.name,
                                    mimeType = file.mimeType,
                                    sizeBytes = file.sizeBytes,
                                    uri = file.uri,
                                    onPreview = {
                                        previewFile = PreviewTarget(file.uri, file.mimeType, file.name)
                                    },
                                    onRemove = {
                                        picked = picked.filterNot { it.uri == file.uri }
                                    }
                                )
                            }
                            items(sendableFiles, key = { it.id }) { item ->
                                FileChip(
                                    fileName = item.fileName,
                                    mimeType = item.mimeType,
                                    sizeBytes = item.sizeBytes,
                                    uri = item.contentUri,
                                    onPreview = {
                                        previewFile = PreviewTarget(
                                            item.contentUri,
                                            item.mimeType,
                                            item.fileName
                                        )
                                    },
                                    onRemove = { onRemoveQueued(item.id) }
                                )
                            }
                            item { AddFileTile(onClick = { pickMenu = true }) }
                        }
                    }

                    Button(
                        onClick = {
                            // With no files the button is the way in: open the picker.
                            if (shareUris.isEmpty()) {
                                pickLauncher.launch(arrayOf("*/*"))
                            } else {
                                beginShare()
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp)
                            .height(52.dp),
                        shape = PillShape
                    ) {
                        Text(
                            text = when {
                                shareUris.isEmpty() -> "Choose files to share"
                                shareUris.size == 1 -> "Share 1 file"
                                else -> "Share ${shareUris.size} files"
                            },
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            }

            if (recentPeers.isNotEmpty()) {
                item {
                    GroupedCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Recent phones", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    text = "Send the chosen files again with one tap",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = grouped.onPill
                                )
                            }
                            TextButton(onClick = { viewModel.forgetRecentPeers(context) }) {
                                Text("Forget")
                            }
                        }
                        recentPeers.forEach { peer ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(peer.name, style = MaterialTheme.typography.bodyMedium)
                                    Text(
                                        text = "Wi-Fi, fast",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = grouped.onPill
                                    )
                                }
                                TextButton(
                                    onClick = {
                                        if (shareUris.isEmpty()) {
                                            viewModel.showMessage("Choose files first.")
                                        } else {
                                            viewModel.sendToLan(context, peer, shareUris, direction)
                                            picked = emptyList()
                                        }
                                    },
                                    enabled = shareUris.isNotEmpty()
                                ) { Text("Send again") }
                            }
                        }
                    }
                }
            }

            if (choosingDevice) {
                item {
                    GroupedCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Nearby phones", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    text = "Tap a phone to send",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = grouped.onPill
                                )
                            }
                            TextButton(onClick = {
                                choosingDevice = false
                                viewModel.stopSearch()
                            }) { Text("Cancel") }
                        }
                        DeviceRadar(
                            devices = devices,
                            searching = searching,
                            onPick = { device ->
                                viewModel.sendTo(context, device, shareUris, direction)
                                picked = emptyList()
                                choosingDevice = false
                            },
                            peers = lanPeers,
                            onPickPeer = { peer ->
                                viewModel.sendToLan(context, peer, shareUris, direction)
                                picked = emptyList()
                                choosingDevice = false
                            }
                        )
                    }
                }
            }

            if (transfers.isNotEmpty()) {
                item {
                    GroupedSurface {
                        Column(modifier = Modifier.padding(vertical = 6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Recent",
                                    style = MaterialTheme.typography.titleMedium,
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(start = 16.dp, top = 8.dp, bottom = 8.dp)
                                )
                                TextButton(onClick = { viewModel.clearHistory() }) {
                                    Text("Clear")
                                }
                            }
                            transfers.takeLast(8).forEachIndexed { index, transfer ->
                                if (index > 0) {
                                    HorizontalDivider(
                                        color = grouped.hairline,
                                        modifier = Modifier.padding(start = 64.dp)
                                    )
                                }
                                TransferRow(transfer)
                            }
                        }
                    }
                }
            }

            if (message != null) {
                item {
                    Text(
                        text = message.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = grouped.brand
                    )
                }
            }

            item { Spacer(modifier = Modifier.height(4.dp)) }
        }
    }

    if (showPairQr && pairHost != null) {
        val code = remember(pairHost, displayName) {
            QrPair.encode(
                LanPeer(
                    id = pairHost,
                    name = localName(displayName),
                    host = pairHost,
                    port = LanDiscovery.LAN_PORT
                )
            )
        }
        val bitmap = remember(code) { runCatching { generateQrBitmap(code, 640) }.getOrNull() }
        AlertDialog(
            onDismissRequest = { showPairQr = false },
            title = { Text("Your pairing code") },
            text = {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (bitmap != null) {
                        Image(
                            bitmap = bitmap.asImageBitmap(),
                            contentDescription = "Kineto pairing code",
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp)
                        )
                    }
                    Text(
                        text = "On the other phone, tap Scan QR at the top. " +
                            "Both phones must be on the same Wi-Fi.",
                        style = MaterialTheme.typography.bodySmall,
                        color = grouped.onPill,
                        textAlign = TextAlign.Center
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showPairQr = false }) { Text("Close") }
            }
        )
    }

    val preview = previewFile
    if (preview != null) {
        FilePreviewDialog(
            uri = preview.uri,
            mimeType = preview.mimeType,
            fileName = preview.name,
            onDismiss = { previewFile = null }
        )
    }

    val incomingOffer = offer
    if (incomingOffer != null) {
        AlertDialog(
            onDismissRequest = { LanInbox.decide(incomingOffer.id, false) },
            title = { Text("Incoming over Wi-Fi") },
            text = {
                Text(
                    "${incomingOffer.deviceName} wants to send " +
                        if (incomingOffer.fileCount == 1) "1 file." else "${incomingOffer.fileCount} files."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    LanInbox.decide(incomingOffer.id, true)
                    // Manual accept must open the receive animation too, exactly like
                    // an auto-accepted offer does on the server side.
                    NearbyTransferManager.beginLanReceive(
                        deviceName = incomingOffer.deviceName,
                        fileCount = incomingOffer.fileCount,
                        totalBytes = incomingOffer.totalBytes
                    )
                }) {
                    Text("Accept")
                }
            },
            dismissButton = {
                TextButton(onClick = { LanInbox.decide(incomingOffer.id, false) }) {
                    Text("Decline")
                }
            }
        )
    }

    if (showSetup) {
        ModalBottomSheet(
            onDismissRequest = { showSetup = false },
            containerColor = grouped.card
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                Text(
                    text = "Setup",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("This phone's name", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = localName(displayName),
                            style = MaterialTheme.typography.bodySmall,
                            color = grouped.onPill
                        )
                    }
                    TextButton(onClick = {
                        nameDraft = displayName.ifBlank { localName(displayName) }
                        showNameEditor = true
                    }) { Text("Edit") }
                }

                val diagnostics = remember(setupTick) { diagnosticsFor(context) }
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Readiness",
                        style = MaterialTheme.typography.labelLarge,
                        color = grouped.onPill
                    )
                    SetupStatusRow(
                        title = "Nearby permissions",
                        detail = if (diagnostics.permissionsOk) "Granted" else "Missing",
                        ok = diagnostics.permissionsOk,
                        actionLabel = if (diagnostics.permissionsOk) null else "Grant",
                        onAction = if (diagnostics.permissionsOk) null else ({ withPermissions { } })
                    )
                    SetupStatusRow(
                        title = "Bluetooth",
                        detail = if (diagnostics.bluetoothOk) "On" else "Off",
                        ok = diagnostics.bluetoothOk,
                        actionLabel = if (diagnostics.bluetoothOk) null else "Turn on",
                        onAction = if (diagnostics.bluetoothOk) null else ({ withRadio { } })
                    )
                    SetupStatusRow(
                        title = "Location services",
                        detail = if (diagnostics.locationOk) "On" else "Off",
                        ok = diagnostics.locationOk,
                        actionLabel = if (diagnostics.locationOk) null else "Open",
                        onAction = if (diagnostics.locationOk) null else ({
                            runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        })
                    )
                    SetupStatusRow(
                        title = "Wi-Fi",
                        detail = if (diagnostics.wifiOk) "On" else "Off",
                        ok = diagnostics.wifiOk,
                        actionLabel = if (diagnostics.wifiOk) null else "Open",
                        onAction = if (diagnostics.wifiOk) null else ({
                            runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_WIFI_SETTINGS)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        })
                    )
                    SetupStatusRow(
                        title = "Google Play services",
                        detail = if (diagnostics.playServicesOk) "Installed" else "Missing",
                        ok = diagnostics.playServicesOk,
                        actionLabel = null,
                        onAction = null
                    )
                }

                HorizontalDivider(color = grouped.hairline)

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "Remembered phones",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = if (trustedPeers.isEmpty()) {
                            "None yet. Each new phone shows a code once."
                        } else {
                            "${trustedPeers.size} phone${if (trustedPeers.size == 1) "" else "s"} " +
                                "skip the code prompt: ${trustedPeers.take(3).joinToString(", ")}" +
                                if (trustedPeers.size > 3) "…" else ""
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = grouped.onPill
                    )
                    if (trustedPeers.isNotEmpty()) {
                        TextButton(
                            onClick = { viewModel.forgetTrustedPeers(context) },
                            contentPadding = PaddingValues(0.dp)
                        ) { Text("Forget remembered phones") }
                    }
                }

                SetupToggle(
                    title = "Hide when idle",
                    subtitle = "Switch Visible off after 5 minutes without a transfer",
                    checked = autoHideVisible,
                    onCheckedChange = { viewModel.setAutoHideVisible(context, it) }
                )

                SetupToggle(
                    title = "Skip identical copies",
                    subtitle = "Don't save a file again when exactly the same bytes already arrived",
                    checked = skipIdentical,
                    onCheckedChange = { viewModel.setSkipIdenticalFiles(context, it) }
                )

                SetupToggle(
                    title = "Always accept",
                    subtitle = "Skip the prompt only for phones you accepted before",
                    checked = autoAccept,
                    onCheckedChange = { viewModel.setAutoAccept(context, it) }
                )

                if (VisibilityTileService.isAddSupported()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Quick Settings tile", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = "Toggle receiving right next to Wi-Fi and Bluetooth",
                                style = MaterialTheme.typography.bodySmall,
                                color = grouped.onPill
                            )
                        }
                        TextButton(onClick = { VisibilityTileService.requestAdd(context) }) {
                            Text("Add")
                        }
                    }
                }

                SetupToggle(
                    title = "Animate over other apps",
                    subtitle = "Show the transfer animation on top of whatever app is open",
                    checked = animationOverApps,
                    onCheckedChange = { enabled ->
                        if (enabled && !Settings.canDrawOverlays(context)) {
                            runCatching {
                                context.startActivity(
                                    Intent(
                                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        Uri.parse("package:${context.packageName}")
                                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        }
                        AppPreferences.setOverlayAnimation(context, enabled)
                    }
                )

                Text(
                    text = "Received files land in Downloads/Kineto.",
                    style = MaterialTheme.typography.bodySmall,
                    color = grouped.onPill
                )
            }
        }
    }

    if (showNameEditor) {
        AlertDialog(
            onDismissRequest = { showNameEditor = false },
            title = { Text("Phone name") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = nameDraft,
                        onValueChange = { if (it.length <= 24) nameDraft = it },
                        singleLine = true,
                        label = { Text("Shown to nearby phones") }
                    )
                    Text(
                        text = "Leave empty to use the phone model (${Build.MODEL ?: "Android"}).",
                        style = MaterialTheme.typography.bodySmall,
                        color = grouped.onPill
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.renameSelf(context, nameDraft)
                    showNameEditor = false
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showNameEditor = false }) { Text("Cancel") }
            }
        )
    }
}

/** The file shown in the preview sheet, from either list. */
private data class PreviewTarget(val uri: Uri, val mimeType: String, val name: String)

/** A file chosen in the system picker, kept only for the send in progress. */
internal data class PickedFile(
    val uri: Uri,
    val name: String,
    val sizeBytes: Long,
    val mimeType: String
) {
    fun encode(): String = "$uri\u0002$name\u0002$sizeBytes\u0002$mimeType"

    companion object {
        fun decode(raw: String): PickedFile? {
            val parts = raw.split('\u0002')
            if (parts.size < 4) return null
            val uri = Uri.parse(parts[0])
            if (uri.toString().isBlank()) return null
            return PickedFile(
                uri = uri,
                name = parts[1].ifBlank { "file" },
                sizeBytes = parts[2].toLongOrNull() ?: 0L,
                mimeType = parts[3].ifBlank { "application/octet-stream" }
            )
        }
    }
}

private val pickedSaver = listSaver<List<PickedFile>, String>(
    save = { files -> files.map { it.encode() } },
    restore = { rows -> rows.mapNotNull { PickedFile.decode(it) } }
)

/** Reads the name, size and type the picker does not hand over directly. */
private fun describePickedFile(context: Context, uri: Uri): PickedFile {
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
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(9.dp)
                .clip(CircleShape)
                .background(if (ok) grouped.success else MaterialTheme.colorScheme.error)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = grouped.onPill)
        }
        if (actionLabel != null && onAction != null) {
            TextButton(onClick = onAction) { Text(actionLabel) }
        }
    }
}

@Composable
private fun VisibilityPill(visible: Boolean, onChange: (Boolean) -> Unit) {
    val grouped = LocalGroupedColors.current
    val reduceMotion by AppPreferences.reduceMotion.collectAsState()
    val pulse by rememberInfiniteTransition(label = "visible-pulse").animateFloat(
        initialValue = 0.55f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1700, easing = AppMotion.glide),
            repeatMode = RepeatMode.Reverse
        ),
        label = "visible-dot"
    )
    val dotAlpha = if (reduceMotion) 1f else pulse

    Row(
        modifier = Modifier
            .clip(PillShape)
            .background(if (visible) grouped.brand else grouped.pill)
            .clickable { onChange(!visible) }
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(9.dp)
                .clip(CircleShape)
                .background(
                    if (visible) Color.White.copy(alpha = dotAlpha) else grouped.onPill
                )
        )
        Text(
            text = if (visible) "Visible" else "Off",
            style = MaterialTheme.typography.labelLarge,
            color = if (visible) MaterialTheme.colorScheme.onPrimary else grouped.onPill
        )
    }
}

@Composable
private fun SetupToggle(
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
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

    @Composable
    private fun TransferRow(transfer: com.example.kineto.nearby.NearbyTransferManager.Transfer) {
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
                Text(
                    text = humanBytes(transfer.bytesTransferred) +
                        if (transfer.totalBytes > 0L) " of ${humanBytes(transfer.totalBytes)}" else "",
                    style = MaterialTheme.typography.labelSmall.withTabularNumbers(),
                    color = grouped.onPill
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

    // A live bar under the row, so progress is visible in the list and not only in the
    // overlay. It disappears when the row is done.
    if (active && transfer.totalBytes > 0L) {
        LinearProgressIndicator(
            progress = { transfer.progress },
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 48.dp)
                .height(4.dp),
            color = stateColor,
            trackColor = grouped.hairline
        )
    }
    }
}

/** Sends a received file on to another app through the normal Android share sheet. */
private fun shareSavedFile(context: Context, transfer: NearbyTransferManager.Transfer) {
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
private fun openSavedFile(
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

private fun humanBytes(bytes: Long): String = when {
    bytes <= 0L -> "0 B"
    bytes >= 1_000_000_000L -> "%.1f GB".format(bytes / 1_000_000_000.0)
    bytes >= 1_000_000L -> "%.1f MB".format(bytes / 1_000_000.0)
    bytes >= 1_000L -> "%.0f KB".format(bytes / 1_000.0)
    else -> "$bytes B"
}
