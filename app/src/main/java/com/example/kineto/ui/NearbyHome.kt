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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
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
import com.example.kineto.transfer.PortalWarp
import com.example.kineto.transfer.TransferFlowDirection
import com.example.kineto.ui.components.AddFileTile
import com.example.kineto.ui.components.FilePreviewDialog
import com.example.kineto.ui.components.DeviceRadar
import com.example.kineto.ui.components.FileChip
import com.example.kineto.ui.components.GlyphTile
import com.example.kineto.ui.components.GroupedCard
import com.example.kineto.ui.components.GroupedSurface
import com.example.kineto.ui.components.QrPair
import com.example.kineto.ui.components.QrScannerView
import com.example.kineto.ui.components.TransferArrow
import com.example.kineto.ui.theme.AppMotion
import com.example.kineto.ui.theme.LocalGroupedColors
import com.example.kineto.ui.theme.PillShape
import com.example.kineto.ui.theme.withTabularNumbers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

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
 * Wi-Fi discovery needs the nearby Wi-Fi permission on Android 13+, and location on
 * Android 12 and below. It never needs Bluetooth.
 */
internal fun missingLanPermissions(context: Context): List<String> {
    val needed = mutableListOf<String>()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        needed += Manifest.permission.NEARBY_WIFI_DEVICES
    } else {
        needed += Manifest.permission.ACCESS_FINE_LOCATION
        needed += Manifest.permission.ACCESS_COARSE_LOCATION
    }
    return needed.filter {
        ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
    }
}

/** Visible also asks for notifications, so the receiver service is shown as running. */
internal fun missingVisibilityPermissions(context: Context): List<String> {
    val needed = missingLanPermissions(context).toMutableList()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        Manifest.permission.POST_NOTIFICATIONS !in needed &&
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) != PackageManager.PERMISSION_GRANTED
    ) {
        needed += Manifest.permission.POST_NOTIFICATIONS
    }
    return needed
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
    val lanVisible by viewModel.lanVisible.collectAsState()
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
    val recentPhonesCollapsed by AppPreferences.recentPhonesCollapsed.collectAsState()
    // Key of the device tile the user just picked, for the circular laser trace.
    var selectedTileKey by remember { mutableStateOf<String?>(null) }
    var selectedTileJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }

    // Hotspot vs Wi-Fi only changes the status label, so a slow poll is enough.
    var hotspotActive by remember { mutableStateOf(false) }
    LaunchedEffect(visible, lanVisible) {
        while (visible && lanVisible) {
            hotspotActive = runCatching {
                NetworkMonitor(context.applicationContext).isHotspot()
            }.getOrDefault(false)
            delay(2000)
        }
        if (!visible || !lanVisible) hotspotActive = false
    }

    val scope = rememberCoroutineScope()
    var choosingDevice by remember { mutableStateOf(false) }
    var pendingAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var nfcListening by remember { mutableStateOf(false) }
    var previewFile by remember { mutableStateOf<PreviewTarget?>(null) }
    // One sheet holds both pairing codes; one sheet explains the hotspot route.
    var showPairSheet by remember { mutableStateOf(false) }
    var pairTab by remember { mutableStateOf(0) }
    var showHotspot by remember { mutableStateOf(false) }
    // One button opens the picker. The menu picks between files and a whole folder,
    // so there is no second row of buttons.
    var pickMenu by remember { mutableStateOf(false) }
    // In-app QR scanner and the peer it connected to when no files were ready yet.
    var showScanner by remember { mutableStateOf(false) }
    var pendingQrPeer by remember { mutableStateOf<LanPeer?>(null) }
    var qrCode by remember { mutableStateOf<String?>(null) }
    var showSetup by remember { mutableStateOf(false) }
    var showNameEditor by remember { mutableStateOf(false) }
    var nameDraft by remember { mutableStateOf("") }

    // The setup sheet polls the radio/permission state so a row turns green as soon as
    // the user comes back from a system settings screen.
    var setupTick by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) {
        AppPreferences.ensureLoaded(context)
        // Opening or swiping to the Phone tab must not start the PC server by itself.
        // Using QR, NFC Tap, or turning Visible on starts it explicitly when needed.
    }
    LaunchedEffect(showSetup) {
        while (showSetup) {
            delay(1200)
            setupTick++
        }
    }

    val listState = rememberLazyListState()
    LaunchedEffect(choosingDevice) {
        // Bring the radar into view instead of leaving it below the fold.
        if (choosingDevice) listState.animateScrollToItem(1)
    }

    val direction = AppPreferences.flowDirection.value
    // The Phone tab only shows phone-to-phone items. Pending/failed entries are the
    // send candidates; completed and received entries are listed as shared files below.
    val phoneFiles = queuedFiles.filter { it.source == QueuedItem.SOURCE_PHONE }
    val sendableFiles = phoneFiles.filter {
        QueuedItem.isPending(it.status) || it.status == QueuedItem.STATUS_FAILED
    }
    val sharedPhoneFiles = phoneFiles.filter { QueuedItem.isCompleted(it.status) }
    val shareUris: List<Uri> = sendableFiles.map { it.contentUri }
    val nfcAvailable = NfcTapHandshakeManager.isAvailable(context)

    // My QR arms the receiver right away, exactly like an NFC tap does, and keeps the
    // auto-accept window open while the code is on screen.
    LaunchedEffect(showPairSheet, pairTab) {
        if (!showPairSheet || pairTab != 0) {
            qrCode = null
            return@LaunchedEffect
        }
        // My QR needs the receiver server on 0.0.0.0 before the code is shown.
        LanInbox.ensureServer(context.applicationContext)
        // QR never plays the NFC Portal Warp: drop any stale tap marker first.
        PortalWarp.cancelPending()
        while (true) {
            val json = runCatching {
                NearbyTransferManager.prepareTapOffer(context.applicationContext)
            }.getOrNull()
            val obj = runCatching { JSONObject(json ?: "") }.getOrNull()
            val host = obj?.optString("ip")?.trim()?.takeIf { it.isNotBlank() }
            if (host != null) {
                val port = obj.optInt("port", LanDiscovery.LAN_PORT)
                    .takeIf { it in 1..65535 } ?: LanDiscovery.LAN_PORT
                val name = obj.optString("d").ifBlank { localName(displayName) }
                qrCode = QrPair.encode(
                    LanPeer(
                        id = LanDiscovery.instanceId,
                        name = name,
                        host = host,
                        port = port
                    ),
                    pin = obj.optString("pin"),
                    instanceId = LanDiscovery.instanceId
                )
            } else {
                qrCode = null
            }
            delay(15_000)
        }
    }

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

    val lanPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val action = pendingAction
        pendingAction = null
        if (grants.isNotEmpty() && grants.values.all { it }) {
            action?.invoke()
        } else {
            viewModel.showMessage("Wi-Fi, location and notification permissions are needed to be Visible.")
        }
    }

    /**
     * Wi-Fi is the default radio for phone-to-phone sharing. When a Wi-Fi or hotspot
     * address exists, start right away and never ask for Bluetooth. Bluetooth + Nearby
     * is only the fallback when no local network is available.
     */
    fun withRadio(action: () -> Unit) {
        if (NetworkMonitor(context.applicationContext).hasLanAddress()) {
            action()
            return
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
        if (NetworkMonitor(context.applicationContext).hasLanAddress()) {
            val missing = missingLanPermissions(context)
            if (missing.isEmpty()) {
                viewModel.startSearch(context)
            } else {
                pendingAction = { viewModel.startSearch(context) }
                lanPermissionLauncher.launch(missing.toTypedArray())
            }
        } else {
            withPermissions {
                viewModel.startSearch(context)
            }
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
        if (!NetworkMonitor(context.applicationContext).hasLanAddress()) {
            viewModel.showMessage("Connect both phones to Wi-Fi or Hotspot first")
            return
        }
        // An NFC tap needs the receiver server on 0.0.0.0 before the beacon is read.
        LanInbox.ensureServer(context.applicationContext)
        // Prefer Kineto's HCE service while the tap UI is in front, so wallet apps do
        // not take the tap first.
        NfcTapHandshakeManager.setPreferredService(activity)
        val started = NfcTapHandshakeManager.startReader(
            activity = activity,
            onOffer = { offer ->
                nfcListening = false
                NfcTapHandshakeManager.stopReader(activity)
                NfcTapHandshakeManager.clearPreferredService(activity)
                val host = offer.host
                // NFC tap handshake completed: mark the next session for the Portal Warp.
                PortalWarp.markNfcTap(outgoing = true)
                if (!host.isNullOrBlank() && offer.port > 0) {
                    viewModel.sendToLan(
                        context,
                        LanPeer(id = host, name = offer.name, host = host, port = offer.port),
                        shareUris,
                        direction
                    )
                } else {
                    viewModel.connectFromTap(context, offer.name, direction, shareUris)
                }
            },
            onNothing = {
                // Not a Kineto phone. Keep the reader armed and show nothing.
            },
            onFailed = { text ->
                // Only a real tap attempt may show the hold-steady hint. Clear it
                // shortly after, so it never sits on the idle Phone tab.
                if (nfcListening) {
                    viewModel.showMessage(text)
                    scope.launch {
                        delay(4000)
                        if (viewModel.message.value == text) viewModel.clearMessage()
                    }
                }
            }
        )
        nfcListening = started
        if (started) {
            viewModel.showMessage("Hold the two phones back to back.")
        } else {
            NfcTapHandshakeManager.clearPreferredService(activity)
            viewModel.showMessage("Could not start NFC reading.")
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            (context as? Activity)?.let {
                NfcTapHandshakeManager.stopReader(it)
                NfcTapHandshakeManager.clearPreferredService(it)
            }
        }
    }

    val pickLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        val qrPeer = pendingQrPeer
        pendingQrPeer = null
        if (uris.isNotEmpty()) {
            if (qrPeer != null) {
                // A QR scan already connected to this phone: send at once, but never
                // play the NFC-only Portal Warp.
                PortalWarp.cancelPending()
                viewModel.showMessage("Sending to ${qrPeer.name} over Wi-Fi…")
                viewModel.sendToLan(context, qrPeer, uris, direction)
            } else {
                // Queue the picked files in the shared list, so they show under Files
                // and an NFC tap can still send them after this screen is closed.
                scope.launch {
                    val described = withContext(Dispatchers.IO) {
                        uris.map { describePickedFile(context, it) }
                    }
                    described.forEach { file ->
                        onAddFile(file.uri, file.name, file.sizeBytes, file.mimeType)
                    }
                }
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

    // In-app scanner: ask for the camera permission, then show the live preview.
    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            showScanner = true
        } else {
            viewModel.showMessage("Camera permission is needed to scan a QR code.")
        }
    }

    fun openQrScanner() {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            showScanner = true
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    val haptic = LocalHapticFeedback.current

    fun onQrScanned(raw: String) {
        val qrOffer = QrPair.parse(raw)
        if (qrOffer == null) {
            viewModel.showMessage("That is not a Kineto pairing code.")
            return
        }
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        showScanner = false
        if (LanDiscovery.isSelfPeer(
                qrOffer.instanceId.takeIf { it.isNotBlank() },
                qrOffer.host
            )
        ) {
            viewModel.showMessage("That is this phone's own code.")
            return
        }
        if (!NetworkMonitor(context.applicationContext).hasLanAddress()) {
            viewModel.showMessage("Connect both phones to Wi-Fi or Hotspot first")
            return
        }
        val peer = LanPeer(
            id = qrOffer.instanceId.ifBlank { qrOffer.host },
            name = qrOffer.name,
            host = qrOffer.host,
            port = qrOffer.port
        )
        showPairSheet = false
        PortalWarp.cancelPending()
        if (shareUris.isEmpty()) {
            // Same as an NFC tap with nothing queued: connect now, then pick files.
            pendingQrPeer = peer
            viewModel.showMessage("Connected to ${peer.name}. Pick what to send.")
            pickLauncher.launch(arrayOf("*/*"))
        } else {
            viewModel.showMessage("Sending to ${peer.name} over Wi-Fi…")
            viewModel.sendToLan(context, peer, shareUris, direction)
        }
    }

    Column(modifier = modifier) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                GroupedSurface {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Files",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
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

                        val fileCount = sendableFiles.size
                        val totalBytes = sendableFiles.sumOf { it.sizeBytes }

                        if (fileCount == 0) {
                            Text(
                                text = "No files selected",
                                style = MaterialTheme.typography.bodySmall,
                                color = grouped.onPill
                            )
                            Button(
                                onClick = { pickLauncher.launch(arrayOf("*/*")) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(50.dp),
                                shape = PillShape
                            ) {
                                Text(
                                    text = "Choose files to share",
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }
                        } else {
                            Text(
                                text = (if (fileCount == 1) "1 file" else "$fileCount files") +
                                    " \u00b7 " + humanBytes(totalBytes),
                                style = MaterialTheme.typography.bodySmall,
                                color = grouped.onPill
                            )
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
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
                            Button(
                                onClick = { beginShare() },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(52.dp),
                                shape = PillShape
                            ) {
                                Text(
                                    text = if (shareUris.size == 1) {
                                        "Share 1 file"
                                    } else {
                                        "Share ${shareUris.size} files"
                                    },
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }
                        }
                    }
                }
            }

            if (sharedPhoneFiles.isNotEmpty()) {
                item {
                    GroupedSurface {
                        Column(modifier = Modifier.padding(vertical = 6.dp)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Shared files",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f)
                                )
                                Surface(
                                    color = grouped.brandSoft,
                                    contentColor = grouped.brand,
                                    shape = CircleShape
                                ) {
                                    Text(
                                        text = sharedPhoneFiles.size.toString(),
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.padding(
                                            horizontal = 7.dp,
                                            vertical = 1.dp
                                        )
                                    )
                                }
                            }
                            sharedPhoneFiles.takeLast(8).reversed()
                                .forEachIndexed { index, item ->
                                    if (index > 0) {
                                        HorizontalDivider(
                                            color = grouped.hairline,
                                            modifier = Modifier.padding(start = 16.dp)
                                        )
                                    }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = item.fileName,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = (if (item.status == QueuedItem.STATUS_RECEIVED) {
                                                    "Received"
                                                } else {
                                                    "Sent"
                                                }) + " \u00b7 " + humanBytes(item.sizeBytes),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = grouped.onPill
                                            )
                                        }
                                        TextButton(onClick = {
                                            if (!openReceiptFile(context, item)) {
                                                viewModel.showMessage(
                                                    "Open ${item.fileName} from Downloads/Kineto."
                                                )
                                            }
                                        }) { Text("Open") }
                                    }
                                }
                        }
                    }
                }
            }

            item {
                GroupedSurface {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = localName(displayName),
                                    style = MaterialTheme.typography.titleLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = when {
                                        connected != null -> "Connected to $connected"
                                        visible && lanVisible ->
                                            if (hotspotActive) "Visible on Hotspot" else "Visible on Wi-Fi"
                                        visible -> "Visible to nearby phones"
                                        else -> "Tap to receive files"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = grouped.onPill
                                )
                            }
                            VisibilityPill(
                                visible = visible,
                                onChange = { enabled ->
                                    if (enabled) {
                                        val monitor = NetworkMonitor(context.applicationContext)
                                        if (monitor.hasLanAddress()) {
                                            // Wi-Fi first: no Bluetooth check and no prompt.
                                            val missing = missingVisibilityPermissions(context)
                                            if (missing.isEmpty()) {
                                                viewModel.setVisibleOnLan(context)
                                            } else {
                                                pendingAction = { viewModel.setVisibleOnLan(context) }
                                                lanPermissionLauncher.launch(missing.toTypedArray())
                                            }
                                        } else {
                                            // Offline fallback: Bluetooth + Nearby.
                                            withPermissions { viewModel.setVisible(context, true) }
                                        }
                                    } else {
                                        viewModel.setVisible(context, false)
                                    }
                                }
                            )
                        }

                        // The radar takes no space until it is useful.
                        if (choosingDevice ||
                            (visible && (devices.isNotEmpty() || lanPeers.isNotEmpty()))
                        ) {
                            HorizontalDivider(color = grouped.hairline)
                            if (choosingDevice) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Nearby phones",
                                        style = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier.weight(1f)
                                    )
                                    TextButton(onClick = {
                                        choosingDevice = false
                                        selectedTileKey = null
                                        selectedTileJob?.cancel()
                                        viewModel.stopSearch()
                                    }) { Text("Cancel") }
                                }
                            }
                            DeviceRadar(
                                devices = devices,
                                searching = searching,
                                onPick = { device ->
                                    val key = "dev:" + device.endpointId
                                    selectedTileKey = key
                                    selectedTileJob?.cancel()
                                    selectedTileJob = scope.launch {
                                        // Short laser trace on the picked tile, then send.
                                        delay(260)
                                        PortalWarp.cancelPending()
                                        viewModel.sendTo(context, device, shareUris, direction)
                                        choosingDevice = false
                                        delay(850)
                                        if (selectedTileKey == key) selectedTileKey = null
                                    }
                                },
                                peers = lanPeers,
                                onPickPeer = { peer ->
                                    val key = "peer:" + peer.id
                                    selectedTileKey = key
                                    selectedTileJob?.cancel()
                                    selectedTileJob = scope.launch {
                                        delay(260)
                                        PortalWarp.cancelPending()
                                        viewModel.sendToLan(context, peer, shareUris, direction)
                                        choosingDevice = false
                                        delay(850)
                                        if (selectedTileKey == key) selectedTileKey = null
                                    }
                                },
                                selectedPeerId = selectedTileKey
                                    ?.takeIf { it.startsWith("peer:") }
                                    ?.removePrefix("peer:"),
                                selectedDeviceId = selectedTileKey
                                    ?.takeIf { it.startsWith("dev:") }
                                    ?.removePrefix("dev:")
                            )
                        }

                        HorizontalDivider(color = grouped.hairline)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            PairingPill(label = "QR Code", onClick = {
                                pairTab = 0
                                showPairSheet = true
                            })
                            PairingPill(
                                label = if (nfcListening) "Waiting" else "NFC Tap",
                                enabled = nfcAvailable,
                                onClick = { startNfcTap() }
                            )
                            PairingPill(label = "Hotspot", onClick = { showHotspot = true })
                        }
                    }
                }
            }

            if (recentPeers.isNotEmpty()) {
                item {
                    GroupedCard {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    AppPreferences.setRecentPhonesCollapsed(
                                        context,
                                        !recentPhonesCollapsed
                                    )
                                },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (recentPhonesCollapsed) "\u25b8" else "\u25be",
                                style = MaterialTheme.typography.titleMedium,
                                color = grouped.onPill,
                                modifier = Modifier.padding(end = 6.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text("Recent phones", style = MaterialTheme.typography.titleMedium)
                                    Surface(
                                        color = grouped.brandSoft,
                                        contentColor = grouped.brand,
                                        shape = CircleShape
                                    ) {
                                        Text(
                                            text = recentPeers.size.toString(),
                                            style = MaterialTheme.typography.labelSmall,
                                            modifier = Modifier.padding(
                                                horizontal = 7.dp,
                                                vertical = 1.dp
                                            )
                                        )
                                    }
                                }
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
                        AnimatedVisibility(visible = !recentPhonesCollapsed) {
                            Column {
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
                                                    PortalWarp.cancelPending()
                                                    viewModel.sendToLan(context, peer, shareUris, direction)
                                                }
                                            },
                                            enabled = shareUris.isNotEmpty()
                                        ) { Text("Send again") }
                                    }
                                }
                            }
                        }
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

    if (showPairSheet) {
        val bitmap = remember(qrCode) {
            qrCode?.let { runCatching { generateQrBitmap(it, 720) }.getOrNull() }
        }
        ModalBottomSheet(
            onDismissRequest = { showPairSheet = false },
            containerColor = grouped.card
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Text(
                    text = "Pair with a code",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PairTab(label = "My QR", selected = pairTab == 0, onClick = { pairTab = 0 })
                    PairTab(
                        label = "Scan QR",
                        selected = pairTab == 1,
                        onClick = {
                            pairTab = 1
                            openQrScanner()
                        }
                    )
                }
                if (pairTab == 0) {
                    if (bitmap == null) {
                        Text(
                            text = "Join Wi-Fi to make your code.",
                            style = MaterialTheme.typography.bodySmall,
                            color = grouped.onPill
                        )
                    } else {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(Color.White)
                                    .padding(10.dp)
                            ) {
                                Image(
                                    bitmap = bitmap.asImageBitmap(),
                                    contentDescription = "Kineto pairing code",
                                    modifier = Modifier.size(220.dp)
                                )
                            }
                            Text(
                                text = "Both phones must be on the same Wi-Fi.",
                                style = MaterialTheme.typography.bodySmall,
                                color = grouped.onPill,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                } else {
                    Text(
                        text = "Point the camera at the other phone's QR code.",
                        style = MaterialTheme.typography.bodySmall,
                        color = grouped.onPill
                    )
                    Button(
                        onClick = { openQrScanner() },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp),
                        shape = PillShape
                    ) {
                        Text("Open scanner", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }

    if (showScanner) {
        Dialog(
            onDismissRequest = { showScanner = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFF0A1128))
            ) {
                QrScannerView(
                    modifier = Modifier.fillMaxSize(),
                    onCode = { raw -> onQrScanned(raw) },
                    onError = { text ->
                        viewModel.showMessage(text)
                        showScanner = false
                    }
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Scan QR code",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { showScanner = false }) {
                        Text("Close", color = Color.White)
                    }
                }
            }
        }
    }

    if (showHotspot) {
        ModalBottomSheet(
            onDismissRequest = { showHotspot = false },
            containerColor = grouped.card
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Text(
                    text = "No shared Wi-Fi?",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "Turn on a hotspot on one phone and join it on the other. " +
                        "Files then travel directly, with no router.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = grouped.onPill
                )
                Button(
                    onClick = {
                        showHotspot = false
                        NetworkMonitor(context.applicationContext).openTetheringSettings()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                    shape = PillShape
                ) {
                    Text("Open hotspot settings", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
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
                        onAction = if (diagnostics.bluetoothOk) null else ({
                            pendingAction = {}
                            bluetoothLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                        })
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

/** Metadata read for a file chosen in the system picker before it enters the queue. */
internal data class PickedFile(
    val uri: Uri,
    val name: String,
    val sizeBytes: Long,
    val mimeType: String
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

/** A compact action pill for the pairing strip. */
@Composable
private fun RowScope.PairingPill(
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val grouped = LocalGroupedColors.current
    Box(
        modifier = Modifier
            .weight(1f)
            .height(44.dp)
            .clip(PillShape)
            .background(grouped.pill)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (enabled) MaterialTheme.colorScheme.primary else grouped.onPill,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** One half of the QR sheet header: My QR or Scan QR. */
@Composable
private fun RowScope.PairTab(label: String, selected: Boolean, onClick: () -> Unit) {
    val grouped = LocalGroupedColors.current
    Box(
        modifier = Modifier
            .weight(1f)
            .height(42.dp)
            .clip(PillShape)
            .background(if (selected) grouped.brand else grouped.pill)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) MaterialTheme.colorScheme.onPrimary else grouped.onPill
        )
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

/**
 * Global one-tap trust prompt (no PIN). Drawn above every tab for an unknown phone offer
 * or a PC browser asking to connect. Closes itself after 60 seconds (counts as Decline).
 */
@Composable
internal fun TrustPromptDialog() {
    val context = LocalContext.current
    val grouped = LocalGroupedColors.current
    val prompt = LanInbox.trustPrompt.collectAsState().value ?: return
    val isPc = prompt.kind == LanInbox.KIND_PC
    LaunchedEffect(prompt.id, prompt.expiresAt) {
        val remaining = prompt.expiresAt - System.currentTimeMillis()
        if (remaining > 0L) delay(remaining + 40L)
        LanInbox.expireStale()
    }

    fun answer(choice: LanInbox.TrustChoice) {
        LanInbox.answerTrust(context, prompt.id, choice)
        if (!isPc && choice != LanInbox.TrustChoice.DECLINE) {
            // Manual accept must open the receive animation too, exactly like an
            // auto-accepted offer does on the server side.
            NearbyTransferManager.beginLanReceive(
                deviceName = prompt.deviceName,
                fileCount = prompt.fileCount,
                totalBytes = prompt.totalBytes
            )
        }
    }

    AlertDialog(
        onDismissRequest = { answer(LanInbox.TrustChoice.DECLINE) },
        title = { Text(if (isPc) "New PC wants to connect" else "Incoming over Wi-Fi") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (isPc) {
                        "${prompt.deviceName} wants to connect to this phone."
                    } else {
                        "${prompt.deviceName} wants to send " +
                            if (prompt.fileCount == 1) "1 file." else "${prompt.fileCount} files."
                    }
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
