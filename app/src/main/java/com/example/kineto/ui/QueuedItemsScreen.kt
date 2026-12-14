package com.example.kineto.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.kineto.R
import com.example.kineto.model.QueuedItem
import com.example.kineto.nearby.NearbyViewModel
import com.example.kineto.prefs.AppPreferences
import com.example.kineto.network.NetworkMonitor
import com.example.kineto.ui.components.FilePreviewDialog
import com.example.kineto.ui.components.FileThumbSurface
import com.example.kineto.ui.components.GearIcon
import com.example.kineto.ui.components.GroupedSurface
import com.example.kineto.ui.components.MinusGlyph
import com.example.kineto.ui.components.SegmentedTabs
import com.example.kineto.ui.theme.AppMotion
import com.example.kineto.ui.theme.CobaltHover
import com.example.kineto.ui.theme.NavyAccent
import com.example.kineto.viewmodel.QueueViewModel
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.launch

private const val MODE_PC = 0
private const val MODE_PHONE = 1

/**
 * Main screen: PC (browser) mode with the shared-file queue and server card, and a
 * Phone mode for direct phone-to-phone transfers.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun QueuedItemsScreen(viewModel: QueueViewModel) {
    val context = LocalContext.current
    val queue by viewModel.queue.collectAsState()
    val status by viewModel.connectionStatus.collectAsState()
    val pin by viewModel.sessionPin.collectAsState()
    val running by viewModel.isServerRunning.collectAsState()
    val autoStart by viewModel.autoStartServer.collectAsState()
    val keepAfterDownload by viewModel.keepAfterDownload.collectAsState()

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var showQr by remember { mutableStateOf(false) }
    var previewItem by remember { mutableStateOf<QueuedItem?>(null) }
    var selecting by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var query by remember { mutableStateOf("") }
    val visibleQueue = remember(queue, query) {
        if (query.isBlank()) queue
        else queue.filter { it.fileName.contains(query.trim(), ignoreCase = true) }
    }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    val pagerState = rememberPagerState(initialPage = MODE_PC) { 2 }
    val nearbyViewModel = remember { NearbyViewModel() }

    val serverUrl = viewModel.serverUrl(status)
    val pairUrl = serverUrl?.let { "$it/?pin=$pin" }

    fun copy(text: String, label: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
        scope.launch { snackbarHostState.showSnackbar("$label copied") }
    }

    Box(modifier = Modifier.fillMaxSize()) {
    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 10.dp, top = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // The same paper-plane "K" as the launcher icon, in white on cobalt.
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(Brush.linearGradient(listOf(CobaltHover, NavyAccent))),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = painterResource(R.drawable.ic_kineto_mark),
                        contentDescription = null,
                        modifier = Modifier.size(21.dp)
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = "Kineto",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .semantics { contentDescription = "Settings" }
                        .clickable { showSettings = true },
                    contentAlignment = Alignment.Center
                ) {
                    GearIcon(color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            SegmentedTabs(
                labels = listOf("PC browser", "Phone"),
                selectedIndex = pagerState.currentPage,
                onSelect = { page ->
                    // A tap still switches, and it moves the pager so both agree.
                    scope.launch { pagerState.animateScrollToPage(page) }
                }
            )

            // Both ways work: tap a tab, or swipe anywhere on the page. The page count
            // is 1 ahead/behind, so the Phone tab keeps its scroll position and picks.
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.weight(1f),
                beyondBoundsPageCount = 1,
                // Settings is drawn above the pager; a swipe there must not change tabs.
                userScrollEnabled = !showSettings
            ) { page ->
            if (page == MODE_PHONE) {
                NearbyHome(
                    viewModel = nearbyViewModel,
                    queuedFiles = queue,
                    modifier = Modifier.fillMaxSize(),
                    onRemoveQueued = { viewModel.removeQueued(it) },
                    onAddFile = { uri, name, size, mime ->
                        viewModel.enqueueCreated(uri, name, size, mime)
                    }
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 12.dp,
                        bottom = 24.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
            item {
                ConnectionStatusBanner(
                    status = status,
                    onRefresh = { viewModel.refreshConnection(context) },
                    onOpenTetheringSettings = {
                        NetworkMonitor(context.applicationContext).openTetheringSettings()
                    }
                )
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Shared files",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    if (queue.isNotEmpty()) {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            shape = CircleShape
                        ) {
                            Text(
                                text = queue.size.toString(),
                                style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                            )
                        }
                        if (selecting) {
                            TextButton(onClick = {
                                selectedIds = if (selectedIds.size == visibleQueue.size) {
                                    emptySet()
                                } else {
                                    visibleQueue.map { it.id }.toSet()
                                }
                            }) {
                                Text(if (selectedIds.size == visibleQueue.size) "None" else "All")
                            }
                        }
                        TextButton(onClick = {
                            selecting = !selecting
                            if (!selecting) selectedIds = emptySet()
                        }) {
                            Text(if (selecting) "Done" else "Select")
                        }
                    }
                }
            }

            if (queue.isNotEmpty()) {
                item {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("Search files") },
                        trailingIcon = {
                            if (query.isNotEmpty()) {
                                TextButton(onClick = { query = "" }) { Text("Clear") }
                            }
                        }
                    )
                }
            }

            if (queue.isEmpty()) {
                item { EmptyQueueCard() }
            } else if (visibleQueue.isEmpty()) {
                item {
                    Text(
                        text = "No file matches \"$query\".",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                items(visibleQueue, key = { it.id }) { item ->
                    QueuedItemRow(
                        item = item,
                        onRemove = { viewModel.removeQueued(item.id) },
                        onPreview = { previewItem = item },
                        selecting = selecting,
                        checked = item.id in selectedIds,
                        onToggleSelect = {
                            selectedIds = if (item.id in selectedIds) {
                                selectedIds - item.id
                            } else {
                                selectedIds + item.id
                            }
                        }
                    )
                }
                item {
                    if (selecting && selectedIds.isNotEmpty()) {
                        Button(
                            onClick = {
                                selectedIds.forEach { id -> viewModel.removeQueued(id) }
                                selectedIds = emptySet()
                                selecting = false
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                if (selectedIds.size == 1) {
                                    "Remove 1 file"
                                } else {
                                    "Remove ${selectedIds.size} files"
                                }
                            )
                        }
                    } else {
                        OutlinedButton(
                            onClick = { viewModel.clearQueue() },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Clear queue")
                        }
                    }
                }
            }

            item {
                ServerInfoCard(
                    isServerRunning = running,
                    serverUrl = serverUrl,
                    sessionPin = pin,
                    autoStartServer = autoStart,
                    keepAfterDownload = keepAfterDownload,
                    onCopyLink = { pairUrl?.let { copy(it, "Link with PIN") } },
                    onCopyPin = { copy(pin, "PIN") },
                    onShowQr = { showQr = true },
                    onStart = { viewModel.startServer(context) },
                    onStop = { viewModel.stopServer(context) },
                    onRegeneratePin = { viewModel.regeneratePin() },
                    onAutoStartChange = { viewModel.setAutoStartServer(context, it) },
                    onKeepAfterDownloadChange = { viewModel.setKeepAfterDownload(context, it) }
                )
            }

            item { Spacer(modifier = Modifier.height(4.dp)) }
                }
            }
            }
        }
    }

        AnimatedVisibility(
            visible = showSettings,
            enter = slideInHorizontally(
                animationSpec = tween(320, easing = AppMotion.glide)
            ) { full -> full / 6 } + fadeIn(animationSpec = tween(200)),
            exit = slideOutHorizontally(
                animationSpec = tween(260, easing = AppMotion.glide)
            ) { full -> full / 8 } + fadeOut(animationSpec = tween(160))
        ) {
            SettingsScreen(
                nearby = nearbyViewModel,
                queue = viewModel,
                onBack = { showSettings = false }
            )
        }
    }

    if (showQr && pairUrl != null) {
        QrDialog(url = pairUrl, pin = pin, onDismiss = { showQr = false })
    }

    val shownPreview = previewItem
    if (shownPreview != null) {
        FilePreviewDialog(
            uri = shownPreview.contentUri,
            mimeType = shownPreview.mimeType,
            fileName = shownPreview.fileName,
            onDismiss = { previewItem = null }
        )
    }

    NearbyIncomingDialog(nearbyViewModel)
}

/** A quiet heartbeat: the dot pings only while the server is up. */
@Composable
private fun ServerHeartbeat(running: Boolean) {
    val reduceMotion by AppPreferences.reduceMotion.collectAsState()
    val phase by rememberInfiniteTransition(label = "heartbeat").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1800, easing = LinearEasing)),
        label = "heartbeat-phase"
    )
    val live = running && !reduceMotion
    val liveColor = MaterialTheme.colorScheme.primary
    val idleColor = MaterialTheme.colorScheme.onSurfaceVariant

    Canvas(Modifier.size(18.dp)) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val dot = size.minDimension * 0.16f
        if (live) {
            drawCircle(
                color = liveColor.copy(alpha = (1f - phase) * 0.45f),
                radius = dot + size.minDimension * 0.28f * phase,
                center = center,
                style = Stroke(width = 1.4.dp.toPx())
            )
        }
        drawCircle(
            color = if (running) liveColor else idleColor,
            radius = dot,
            center = center
        )
    }
}

@Composable
private fun ConnectionStatusBanner(
    status: NetworkMonitor.ConnectionStatus,
    onRefresh: () -> Unit,
    onOpenTetheringSettings: () -> Unit
) {
    val container = when {
        status.isUsbTethering -> MaterialTheme.colorScheme.primaryContainer
        status.isConnected -> MaterialTheme.colorScheme.secondaryContainer
        else -> MaterialTheme.colorScheme.errorContainer
    }
    val content = when {
        status.isUsbTethering -> MaterialTheme.colorScheme.onPrimaryContainer
        status.isConnected -> MaterialTheme.colorScheme.onSecondaryContainer
        else -> MaterialTheme.colorScheme.onErrorContainer
    }
    val title = when {
        status.isUsbTethering -> "USB tethering active"
        status.isConnected -> "Connected to a local network"
        else -> "No network connection"
    }
    val detail = when {
        status.isUsbTethering -> status.ipAddress ?: ""
        status.isConnected -> status.ipAddress ?: ""
        else -> "Files stay queued until a network is available."
    }

    GroupedSurface(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(color = container, contentColor = content, shape = CircleShape) {
                    Box(modifier = Modifier.size(10.dp))
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (detail.isNotBlank()) {
                        Text(
                            text = detail,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                TextButton(onClick = onRefresh) { Text("Refresh") }
            }

            if (!status.isUsbTethering) {
                TextButton(onClick = onOpenTetheringSettings) {
                    Text("Open USB tethering settings")
                }
            }
        }
    }
}

@Composable
private fun EmptyQueueCard() {
    GroupedSurface(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 28.dp, horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "No files yet",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "Open any app, tap Share and choose Kineto. The file shows up here.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun ServerInfoCard(
    isServerRunning: Boolean,
    serverUrl: String?,
    sessionPin: String,
    autoStartServer: Boolean,
    keepAfterDownload: Boolean,
    onCopyLink: () -> Unit,
    onCopyPin: () -> Unit,
    onShowQr: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRegeneratePin: () -> Unit,
    onAutoStartChange: (Boolean) -> Unit,
    onKeepAfterDownloadChange: (Boolean) -> Unit
) {
    GroupedSurface(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ServerHeartbeat(running = isServerRunning)
                    Column {
                        Text(
                            text = if (isServerRunning) "Server running" else "Server stopped",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = if (isServerRunning) "Ready for your PC" else "Start it to accept connections",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Button(
                    onClick = if (isServerRunning) onStop else onStart,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isServerRunning) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        contentColor = if (isServerRunning) {
                            MaterialTheme.colorScheme.onError
                        } else {
                            MaterialTheme.colorScheme.onPrimary
                        }
                    )
                ) {
                    Text(if (isServerRunning) "Stop" else "Start")
                }
            }

            HorizontalDivider()

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Open on your PC",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = serverUrl ?: "Connect to Wi-Fi or USB tethering first",
                    style = MaterialTheme.typography.titleMedium,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onCopyLink,
                    enabled = serverUrl != null
                ) {
                    Text("Copy link")
                }
                OutlinedButton(
                    onClick = onShowQr,
                    enabled = serverUrl != null
                ) {
                    Text("QR code")
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Session PIN",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = sessionPin,
                        fontSize = 34.sp,
                        letterSpacing = 6.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(onClick = onCopyPin) { Text("Copy") }
                    if (isServerRunning) {
                        TextButton(onClick = onRegeneratePin) { Text("New PIN") }
                    }
                }
            }

            Text(
                text = "Enter this PIN on the PC page, or copy the link - it includes the PIN.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            HorizontalDivider()

            SettingRow(
                title = "Start server on launch",
                subtitle = "Turns on automatically when the app opens",
                checked = autoStartServer,
                onCheckedChange = onAutoStartChange
            )

            SettingRow(
                title = "Keep files after download",
                subtitle = "Files stay in the queue so you can download them again",
                checked = keepAfterDownload,
                onCheckedChange = onKeepAfterDownloadChange
            )
        }
    }
}

@Composable
private fun SettingRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun QueuedItemRow(
    item: QueuedItem,
    onRemove: () -> Unit,
    onPreview: () -> Unit,
    selecting: Boolean = false,
    checked: Boolean = false,
    onToggleSelect: () -> Unit = {}
) {
    GroupedSurface(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (selecting) Modifier.clickable(onClick = onToggleSelect) else Modifier
                )
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (selecting) {
                Checkbox(checked = checked, onCheckedChange = { onToggleSelect() })
            }
            FileThumbSurface(
                uri = item.contentUri,
                mimeType = item.mimeType,
                fileName = item.fileName,
                modifier = Modifier.size(44.dp),
                onClick = onPreview
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.fileName,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = typeLabel(item.mimeType) + " - " + humanSize(item.sizeBytes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            StatusChip(status = item.status)
            Box(
                modifier = Modifier
                    .size(26.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .semantics { contentDescription = "Remove ${item.fileName}" }
                    .clickable(onClick = onRemove),
                contentAlignment = Alignment.Center
            ) {
                MinusGlyph(color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun StatusChip(status: String) {
    val label = when (status) {
        QueuedItem.STATUS_SENT -> "Sent"
        QueuedItem.STATUS_DOWNLOADING -> "Sending"
        QueuedItem.STATUS_RECEIVING -> "Receiving"
        QueuedItem.STATUS_RECEIVED -> "Received"
        else -> "Queued"
    }
    val container = when (status) {
        QueuedItem.STATUS_SENT, QueuedItem.STATUS_RECEIVED ->
            MaterialTheme.colorScheme.tertiaryContainer
        QueuedItem.STATUS_DOWNLOADING, QueuedItem.STATUS_RECEIVING ->
            MaterialTheme.colorScheme.secondaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val content = when (status) {
        QueuedItem.STATUS_SENT, QueuedItem.STATUS_RECEIVED ->
            MaterialTheme.colorScheme.onTertiaryContainer
        QueuedItem.STATUS_DOWNLOADING, QueuedItem.STATUS_RECEIVING ->
            MaterialTheme.colorScheme.onSecondaryContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(color = container, contentColor = content, shape = CircleShape) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}

@Composable
internal fun QrDialog(url: String, pin: String, onDismiss: () -> Unit) {
    val bitmap = remember(url) {
        runCatching { generateQrBitmap(url, 640) }.getOrNull()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Scan from your PC") },
        text = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = "QR code for $url",
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp)
                    )
                } else {
                    Text("Could not create the QR code.")
                }
                Text(
                    text = url,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = "PIN $pin is included in the link.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

internal fun generateQrBitmap(text: String, size: Int): Bitmap {
    val hints = mapOf(
        EncodeHintType.MARGIN to 1,
        EncodeHintType.CHARACTER_SET to "UTF-8"
    )
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints)
    val pixels = IntArray(size * size)
    val dark = 0xFF0B1F3A.toInt()
    val light = 0xFFFFFFFF.toInt()
    for (y in 0 until size) {
        val offset = y * size
        for (x in 0 until size) {
            pixels[offset + x] = if (matrix.get(x, y)) dark else light
        }
    }
    return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
}

private fun typeLabel(mimeType: String): String = when {
    mimeType.startsWith("image/") -> "Image"
    mimeType.startsWith("video/") -> "Video"
    mimeType.startsWith("audio/") -> "Audio"
    mimeType.startsWith("text/") -> "Text"
    mimeType.contains("pdf") -> "PDF"
    mimeType.contains("zip") || mimeType.contains("compressed") -> "Archive"
    mimeType.isBlank() -> "File"
    else -> "File"
}

private fun humanSize(bytes: Long): String = when {
    bytes <= 0 -> "unknown size"
    bytes >= 1_000_000_000 -> "%.1f GB".format(bytes / 1_000_000_000.0)
    bytes >= 1_000_000 -> "%.1f MB".format(bytes / 1_000_000.0)
    bytes >= 1_000 -> "%.0f KB".format(bytes / 1_000.0)
    else -> "$bytes bytes"
}
