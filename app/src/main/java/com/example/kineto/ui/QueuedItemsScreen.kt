package com.example.kineto.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.kineto.service.NotificationPermissionGate
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.example.kineto.AppVersion
import com.example.kineto.R
import com.example.kineto.clipboard.ClipboardHandoff
import com.example.kineto.clipboard.ClipboardSource
import com.example.kineto.clipboard.ClipboardState
import com.example.kineto.model.QueuedItem
import com.example.kineto.nearby.NearbyFileStore
import com.example.kineto.nearby.NearbyViewModel
import com.example.kineto.network.LanInbox
import com.example.kineto.network.NetworkMonitor
import com.example.kineto.prefs.AppPreferences
import com.example.kineto.prefs.HTTP_WARNING_TEXT
import com.example.kineto.prefs.shouldShowHttpWarning
import com.example.kineto.privacy.PrivacyControls
import com.example.kineto.service.KinetoServerService
import com.example.kineto.service.UniversalRefresh
import com.example.kineto.service.VideoTransferCoordinator
import com.example.kineto.transfer.TransferFormat
import com.example.kineto.transfer.UnifiedTransfer
import com.example.kineto.transfer.UnifiedTransfers
import com.example.kineto.ui.components.FileKind
import com.example.kineto.ui.components.FilePreviewDialog
import com.example.kineto.ui.components.FileThumbSurface
import com.example.kineto.ui.components.AppleRow
import com.example.kineto.ui.components.CircleIconButton
import com.example.kineto.ui.components.Hairline
import com.example.kineto.ui.components.MonoSwitch
import com.example.kineto.ui.components.PillButton
import com.example.kineto.ui.components.RowAction
import com.example.kineto.ui.components.TonalPill
import com.example.kineto.ui.components.pressBounce
import com.example.kineto.ui.components.FileTypeMark
import com.example.kineto.ui.components.GearIcon
import com.example.kineto.ui.components.GroupedSurface
import com.example.kineto.ui.components.fileKindFor
import com.example.kineto.ui.theme.AppMotion
import com.example.kineto.ui.theme.LocalGroupedColors
import com.example.kineto.ui.theme.withTabularNumbers
import com.example.kineto.viewmodel.QueueViewModel
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

import com.example.kineto.ui.components.MainHeader
import com.example.kineto.ui.components.RefreshGlyph
import com.example.kineto.ui.components.HistoryClockGlyph
import com.example.kineto.ui.components.DockedModeSwitcher
import com.example.kineto.ui.components.StatusHeroCard
import com.example.kineto.ui.components.ShareLinkPill
import com.example.kineto.ui.components.StopServerPill
import com.example.kineto.ui.components.ServerHeartbeat
import com.example.kineto.ui.components.EmptyQueueCard
import com.example.kineto.ui.components.ActiveTransfersCard
import com.example.kineto.ui.components.QueuedItemRow
import com.example.kineto.ui.components.StatusChip
import com.example.kineto.ui.components.IncognitoEyeGlyph

internal const val MODE_PC = 0
internal const val MODE_PHONE = 1

/**
 * Main screen: PC (browser) mode with the shared-file queue and server card, and a
 * Phone mode for direct phone-to-phone transfers.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun QueuedItemsScreen(viewModel: QueueViewModel) {
    val context = LocalContext.current
    val grouped = LocalGroupedColors.current
    val haptics = LocalHapticFeedback.current
    val queue by viewModel.queue.collectAsState()
    val status by viewModel.connectionStatus.collectAsState()
    val running by viewModel.isServerRunning.collectAsState()
    val usbConnected by viewModel.usbConnected.collectAsState()
    val clipState by ClipboardHandoff.state.collectAsState()
    val autoSync by AppPreferences.clipboardHandoff.collectAsState()
    val incognito by AppPreferences.incognitoMode.collectAsState()
    val scratchpad by AppPreferences.scratchpad.collectAsState()
    val scratchCollapsed by AppPreferences.scratchpadCollapsed.collectAsState()
    val queuePaused by viewModel.queuePaused.collectAsState()
    val tapArmRequest by viewModel.tapArmRequest.collectAsState()
    val activeTransfers by UnifiedTransfers.items.collectAsState()

    val scope = rememberCoroutineScope()
    var previewItem by remember { mutableStateOf<QueuedItem?>(null) }
    val openPreview: (QueuedItem) -> Unit = { item ->
        val sessionId = item.previewSessionId
        if (sessionId == null || !VideoTransferCoordinator.showPlayback(sessionId)) {
            previewItem = item
        }
    }
    var selecting by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var query by remember { mutableStateOf("") }
    // The PC section shows PC-tab items and items shared into Kineto from other apps;
    // phone-tab manual items stay isolated to the Phone tab.
    val pcFiles = remember(queue) {
        queue.filter { it.source == QueuedItem.SOURCE_PC || it.shared }
    }
    val visibleQueue = remember(pcFiles, query) {
        if (query.isBlank()) pcFiles
        else pcFiles.filter { it.fileName.contains(query.trim(), ignoreCase = true) }
    }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var showHistory by rememberSaveable { mutableStateOf(false) }
    // System Back and the edge-swipe gesture close History instead of the app.
    BackHandler(enabled = showHistory) {
        showHistory = false
    }
    var showNotifRationale by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var showActiveRefreshPrompt by remember { mutableStateOf(false) }
    // The text box follows the shared value, but never overwrites what is being typed.
    var clipDraft by remember { mutableStateOf(clipState.text) }
    var clipEditing by remember { mutableStateOf(false) }
    var savingLink by remember { mutableStateOf(false) }
    LaunchedEffect(clipState.version) {
        if (!clipEditing) clipDraft = clipState.text
    }
    var scratchDraft by remember { mutableStateOf(scratchpad.text) }
    var scratchFocused by remember { mutableStateOf(false) }
    var scratchDirty by remember { mutableStateOf(false) }
    LaunchedEffect(scratchpad.version, scratchFocused, scratchDirty) {
        // Never overwrite mid-edit, but pick up any remote change once the keyboard
        // leaves the field (a skipped version change must not be lost).
        if (!scratchFocused && !scratchDirty && scratchDraft != scratchpad.text) {
            scratchDraft = scratchpad.text
        }
    }
    LaunchedEffect(scratchDraft, scratchDirty) {
        if (scratchDirty && scratchDraft != scratchpad.text) {
            delay(350)
            AppPreferences.updateScratchpad(
                context,
                scratchDraft,
                AppPreferences.SCRATCHPAD_SOURCE_PHONE
            )
            scratchDirty = false
        } else if (scratchDirty && scratchDraft == scratchpad.text) {
            scratchDirty = false
        }
    }
    var mode by rememberSaveable { mutableStateOf(MODE_PC) }
    val pagerState = rememberPagerState(initialPage = mode, pageCount = { 2 })
    // A home-screen widget tap opens the Phone tab so the reader arms in one touch.
    LaunchedEffect(tapArmRequest) {
        if (tapArmRequest > 0) mode = MODE_PHONE
    }
    // Keep the docked control and the pager in sync in both directions.
    LaunchedEffect(pagerState.currentPage) {
        if (mode != pagerState.currentPage) mode = pagerState.currentPage
    }
    LaunchedEffect(mode) {
        if (pagerState.currentPage != mode) {
            pagerState.animateScrollToPage(
                page = mode,
                animationSpec = tween(durationMillis = 260, easing = AppMotion.glide)
            )
        }
    }
    val nearbyViewModel = remember { NearbyViewModel() }
    val activePort by LanInbox.activePortFlow.collectAsState()

    // The single screen refreshes the LAN address/status while it is visible. The server
    // is controlled by the PC-link auto start/stop or the explicit Start/Stop actions,
    // never by opening this screen.
    LaunchedEffect(Unit) {
        viewModel.refreshConnection(context)
        while (true) {
            kotlinx.coroutines.delay(2_000L)
            viewModel.refreshConnection(context)
        }
    }

    val serverUrl = viewModel.serverUrl(status, httpPort = activePort)
    val sessionPin by viewModel.sessionPin.collectAsState()
    val certFingerprint by AppPreferences.certFingerprint.collectAsState()
    val httpsOn by viewModel.useHttps.collectAsState()
    val httpWarningSeen by AppPreferences.httpWarningSeen.collectAsState()
    val tlsError by viewModel.tlsError.collectAsState()
    val notifBannerNeeded by NotificationPermissionGate.needsBanner.collectAsState()
    val tlsMessage = tlsError?.takeIf { it.isNotBlank() }
    // One-tap trust: open the plain page so the phone shows the approve prompt.
    // Old ?pin= links still work when someone shares one.
    val pairUrl = serverUrl

    /** The permission is asked only when the user starts the server, never on launch. */
    val needsNotificationPermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) != PackageManager.PERMISSION_GRANTED

    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        NotificationPermissionGate.clear()
        // The server runs with or without the notification. The notification only
        // keeps it alive while the screen is off, so a "no" still starts sharing.
        // An auto-start may already have the server running; never restart it here.
        if (!running) viewModel.startServer(context)
    }

    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNullOrEmpty()) return@rememberLauncherForActivityResult
        // Files picked from the PC tab are PC-sharing items.
        uris.forEach { uri ->
            viewModel.enqueue(context, uri, null, QueuedItem.SOURCE_PC)
        }
    }

    fun feedback() {
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
    }

    fun copy(text: String, label: String) {
        feedback()
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    val startServer: () -> Unit = {
        feedback()
        if (needsNotificationPermission) {
            showNotifRationale = true
        } else {
            viewModel.startServer(context)
        }
    }

    val stopServer: () -> Unit = {
        feedback()
        viewModel.stopServer(context)
    }

    fun runRefresh(confirmed: Boolean) {
        if (refreshing) return
        feedback()
        refreshing = true
        scope.launch {
            val outcome = UniversalRefresh.run(context.applicationContext, confirmed)
            refreshing = false
            if (outcome.needsConfirm) {
                showActiveRefreshPrompt = true
            } else {
                viewModel.refreshConnection(context)
                Toast.makeText(context, outcome.message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = grouped.page
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    MainHeader(
                        incognito = incognito,
                        onToggleIncognito = {
                            feedback()
                            PrivacyControls.setIncognitoMode(context, !incognito)
                        },
                        onRefresh = { runRefresh(confirmed = false) },
                        refreshing = refreshing,
                        onOpenSettings = { showSettings = true },
                        onOpenHistory = { showHistory = true }
                    )
                    if (needsNotificationPermission && notifBannerNeeded) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Notifications are off",
                                        style = MaterialTheme.typography.titleSmall
                                    )
                                    Text(
                                        text = "The server started without notification " +
                                            "permission. Allow it so Android can keep the " +
                                            "server running with the screen off.",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                                TextButton(onClick = {
                                    NotificationPermissionGate.clear()
                                    notificationLauncher.launch(
                                        Manifest.permission.POST_NOTIFICATIONS
                                    )
                                }) { Text("Allow") }
                                TextButton(onClick = {
                                    NotificationPermissionGate.clear()
                                }) { Text("Later") }
                            }
                        }
                    }
                    if (activeTransfers.isNotEmpty()) {
                        ActiveTransfersCard(
                            items = activeTransfers,
                            onCancel = { key ->
                                feedback()
                                if (key.startsWith("q:")) {
                                    val id = key.removePrefix("q:")
                                    val item = queue.firstOrNull { it.id == id }
                                    if (item != null && item.source == QueuedItem.SOURCE_PHONE) {
                                        nearbyViewModel.cancelActive()
                                    } else {
                                        KinetoServerService.cancelTransfer(context, id)
                                    }
                                } else if (key.startsWith("n:")) {
                                    nearbyViewModel.cancelActive()
                                }
                            },
                            onRetry = { key ->
                                feedback()
                                if (key.startsWith("q:")) {
                                    val id = key.removePrefix("q:")
                                    val item = queue.firstOrNull { it.id == id }
                                    if (item != null && (item.source == QueuedItem.SOURCE_PHONE ||
                                            item.shared)
                                    ) {
                                        nearbyViewModel.retryQueuedItem(context, id)
                                    } else {
                                        viewModel.retryItem(id)
                                    }
                                } else if (key.startsWith("n:")) {
                                    val payload = key.removePrefix("n:").toLongOrNull()
                                    nearbyViewModel.transfers.value
                                        .firstOrNull { it.payloadId == payload }
                                        ?.let { nearbyViewModel.retry(context, it) }
                                }
                            }
                        )
                    }
                    HorizontalPager(
                        state = pagerState,
                        modifier = Modifier
                            .fillMaxSize()
                            .weight(1f)
                    ) { page ->
                    if (page == MODE_PC) {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(
                                start = 16.dp,
                                end = 16.dp,
                                top = 10.dp,
                                bottom = 112.dp
                            ),
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                // Header is pinned above the pager.
                if (tlsMessage != null) {
                    item {
                        GroupedSurface(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = "HTTPS error",
                                    style = MaterialTheme.typography.titleSmall
                                )
                                Text(
                                    text = tlsMessage,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = grouped.onPill
                                )
                            }
                        }
                    }
                }

                // ---------------------------------------------------- server status + link
                item {
                    StatusHeroCard(
                        running = running,
                        status = status,
                        usbConnected = usbConnected,
                        serverUrl = serverUrl,
                        pin = sessionPin,
                        fingerprint = certFingerprint,
                        httpsOn = httpsOn,
                        onStart = startServer,
                        onStop = stopServer,
                        onShareLink = {
                            if (pairUrl != null) {
                                feedback()
                                val share = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(
                                        Intent.EXTRA_TEXT,
                                        "Open Kineto on your PC: $pairUrl"
                                    )
                                }
                                runCatching {
                                    context.startActivity(
                                        Intent.createChooser(share, "Share Kineto link")
                                    )
                                }
                            }
                        },
                        onCopyUrl = {
                            serverUrl?.let { url -> copy(url, "Server URL") }
                        },
                        onCopyPin = {
                            if (sessionPin.isNotBlank()) copy(sessionPin, "PIN")
                        },
                        onOpenTethering = {
                            feedback()
                            NetworkMonitor(context.applicationContext)
                                .openTetheringSettings()
                        }
                    )
                }

                // ---------------------------------------------------- queue header
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Queue",
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = pcFiles.size.toString(),
                            style = MaterialTheme.typography.bodyMedium,
                            fontFamily = FontFamily.Monospace,
                            color = grouped.onPill
                        )
                        if (pcFiles.isNotEmpty()) {
                            if (selecting) {
                                RowAction(
                                    text = if (selectedIds.size == visibleQueue.size) "None" else "All",
                                    onClick = {
                                        selectedIds =
                                            if (selectedIds.size == visibleQueue.size) {
                                                emptySet()
                                            } else {
                                                visibleQueue.map { it.id }.toSet()
                                            }
                                    }
                                )
                            }
                            if (pcFiles.any {
                                    QueuedItem.isPending(it.status) ||
                                        QueuedItem.isActive(it.status)
                                }
                            ) {
                                RowAction(
                                    text = if (queuePaused) "Resume" else "Pause",
                                    onClick = {
                                        feedback()
                                        viewModel.setQueuePaused(!queuePaused)
                                    }
                                )
                            }
                            if (!selecting) {
                                RowAction(
                                    text = "Add files",
                                    onClick = { filePicker.launch(arrayOf("*/*")) }
                                )
                            }
                            RowAction(
                                text = if (selecting) "Done" else "Select",
                                onClick = {
                                    selecting = !selecting
                                    if (!selecting) selectedIds = emptySet()
                                }
                            )
                            if (!selecting) {
                                RowAction(
                                    text = "Clear",
                                    onClick = {
                                        feedback()
                                        viewModel.clearPcQueue()
                                    }
                                )
                            }
                        }
                    }
                }

                if (pcFiles.isNotEmpty()) {
                    item {
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = { Text("Search files") },
                            trailingIcon = {
                                if (query.isNotEmpty()) {
                                    RowAction(text = "Clear", onClick = { query = "" })
                                }
                            }
                        )
                    }
                }

                if (pcFiles.isEmpty()) {
                    item { EmptyQueueCard(onPickFiles = { filePicker.launch(arrayOf("*/*")) }) }
                } else if (visibleQueue.isEmpty()) {
                    item {
                        Text(
                            text = "No file matches \"$query\".",
                            style = MaterialTheme.typography.bodySmall,
                            color = grouped.onPill,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                    }
                } else {
                    // One grouped block with hairline rows, not a box per file.
                    item {
                        GroupedSurface(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .animateContentSize(animationSpec = AppMotion.bouncySize)
                            ) {
                                visibleQueue.forEachIndexed { index, item ->
                                    if (index > 0) Hairline(startIndent = 70.dp)
                                    QueuedItemRow(
                                        item = item,
                                        sentBadge = when {
                                            !item.shared -> null
                                            item.phoneSent -> "Sent to phone"
                                            item.pcSent -> "Sent to PC"
                                            else -> null
                                        },
                                        onRemove = { viewModel.removeQueued(item.id) },
                                        onPreview = { openPreview(item) },
                                        selecting = selecting,
                                        checked = item.id in selectedIds,
                                        onToggleSelect = {
                                            selectedIds = if (item.id in selectedIds) {
                                                selectedIds - item.id
                                            } else {
                                                selectedIds + item.id
                                            }
                                        },
                                        modifier = Modifier.animateContentSize(
                                            animationSpec = AppMotion.bouncySize
                                        ),
                                        onMoveToTop = {
                                            feedback()
                                            viewModel.moveToTop(item.id)
                                        },
                                        onPause = {
                                            feedback()
                                            viewModel.setQueuePaused(true)
                                        },
                                        onStop = {
                                            feedback()
                                            when (item.status) {
                                                QueuedItem.STATUS_DOWNLOADING ->
                                                    KinetoServerService.cancelTransfer(context, item.id)
                                                QueuedItem.STATUS_RECEIVING,
                                                QueuedItem.STATUS_SENDING -> {
                                                    KinetoServerService.cancelTransfer(context, item.id)
                                                    nearbyViewModel.cancelActive()
                                                }
                                                else -> Unit
                                            }
                                        },
                                        onResume = {
                                            feedback()
                                            viewModel.setQueuePaused(false)
                                        },
                                        onRetry = {
                                            feedback()
                                            nearbyViewModel.retryQueuedItem(context, item.id)
                                        },
                                        onOpenFile = {
                                            feedback()
                                            openReceiptFile(context, item)
                                        },
                                        onOpenFolder = {
                                            feedback()
                                            openReceiptFolder(context, item)
                                        },
                                        onShareAgain = {
                                            feedback()
                                            viewModel.requeueItem(item.id)
                                        }
                                    )
                                }
                            }
                        }
                    }
                    if (selecting && selectedIds.isNotEmpty()) {
                        item {
                            PillButton(
                                text = if (selectedIds.size == 1) {
                                    "Remove 1 file"
                                } else {
                                    "Remove ${selectedIds.size} files"
                                },
                                onClick = {
                                    feedback()
                                    selectedIds.forEach { id -> viewModel.removeQueued(id) }
                                    selectedIds = emptySet()
                                    selecting = false
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }

                // ---------------------------------------------------- clipboard
                item {
                    val link = ClipboardHandoff.normalizeLink(
                        clipDraft.trim().ifBlank { clipState.text }
                    )
                    val canSaveLink = link != null &&
                        ClipboardHandoff.isDownloadableLink(link)
                    ClipboardCard(
                        state = clipState,
                        serverRunning = running,
                        draft = clipDraft,
                        link = link,
                        canSaveLink = canSaveLink,
                        savingLink = savingLink,
                        onDraftChange = {
                            clipDraft = it
                            clipEditing = true
                        },
                        onSendClipboard = {
                            // Single smart action: read the phone clipboard
                            // and hand off text, code or a link to the PC.
                            val fromClipboard = ClipboardHandoff
                                .readClipboard(context)
                                ?.trim()
                                .orEmpty()
                            val value = fromClipboard.ifBlank {
                                clipDraft.trim()
                            }
                            if (value.isNotBlank()) {
                                feedback()
                                ClipboardHandoff.updateFromPhone(value)
                                clipEditing = false
                                clipDraft = ClipboardHandoff.state.value.text
                            }
                        },
                        onOpenLink = { url ->
                            feedback()
                            val intent = Intent(
                                Intent.ACTION_VIEW,
                                Uri.parse(url)
                            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            runCatching {
                                context.startActivity(intent)
                            }
                        },
                        onSaveLink = { url ->
                            if (!savingLink) {
                                feedback()
                                savingLink = true
                                scope.launch {
                                    val result = ClipboardHandoff.saveLink(
                                        context.applicationContext,
                                        url
                                    )
                                    savingLink = false
                                    result.onSuccess { saved ->
                                        viewModel.enqueueCreated(
                                            saved.uri,
                                            saved.fileName,
                                            saved.sizeBytes,
                                            saved.mimeType,
                                            QueuedItem.SOURCE_PC
                                        )
                                    }
                                }
                            }
                        },
                        autoSync = autoSync,
                        onAutoSyncChange = {
                            AppPreferences.setClipboardHandoff(context, it)
                        }
                    )
                }

                // ---------------------------------------------------- scratchpad
                item {
                    ScratchpadCard(
                        state = scratchpad,
                        draft = scratchDraft,
                        incognito = incognito,
                        serverRunning = running,
                        collapsed = scratchCollapsed,
                        onToggleCollapsed = {
                            feedback()
                            AppPreferences.setScratchpadCollapsed(
                                context,
                                !scratchCollapsed
                            )
                        },
                        onDraftChange = { value ->
                            scratchDraft = value
                            scratchDirty = true
                        },
                        onFocusChange = { focused ->
                            scratchFocused = focused
                            if (!focused && !scratchDirty) {
                                scratchDraft = scratchpad.text
                            }
                        },
                        onCopy = {
                            val text = scratchDraft.ifBlank {
                                scratchpad.text
                            }
                            if (text.isNotBlank()) {
                                copy(text, "Scratchpad")
                            }
                        },
                        onClear = {
                            feedback()
                            scratchDirty = false
                            scratchDraft = ""
                            AppPreferences.clearScratchpad(context)
                        }
                    )
                }

                item { Spacer(modifier = Modifier.height(8.dp)) }
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(
                                start = 16.dp,
                                end = 16.dp,
                                top = 10.dp,
                                bottom = 112.dp
                            ),
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            item {
                                NearbyHome(
                                    viewModel = nearbyViewModel,
                                    queuedFiles = queue,
                                    modifier = Modifier.fillMaxWidth(),
                                    armTapRequest = tapArmRequest,
                                    onTapArmHandled = { viewModel.consumeTapArmRequest() },
                                    onRemoveQueued = { viewModel.removeQueued(it) },
                                    onClearQueue = {
                                        feedback()
                                        viewModel.clearQueue()
                                    },
                                    onAddFile = { uri, name, size, mime ->
                                        viewModel.enqueueCreated(
                                            uri,
                                            name,
                                            size,
                                            mime,
                                            QueuedItem.SOURCE_PHONE
                                        )
                                    }
                                )
                            }
                            item { Spacer(modifier = Modifier.height(8.dp)) }
                        }
                    }
                }
                }
            }
        }

        // Docked Apple-style segmented control pinned above the nav bar.
        DockedModeSwitcher(
            selected = mode,
            onSelect = { next ->
                if (next != mode) {
                    feedback()
                    mode = next
                }
            },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 12.dp)
        )

        AnimatedVisibility(
            visible = showSettings,
            enter = slideInHorizontally(
                animationSpec = AppMotion.bouncyOffset
            ) { full -> full / 5 } + fadeIn(animationSpec = tween(150)),
            exit = slideOutHorizontally(
                animationSpec = tween(220, easing = AppMotion.glide)
            ) { full -> full / 6 } + fadeOut(animationSpec = tween(140))
        ) {
            SettingsScreen(
                nearby = nearbyViewModel,
                queue = viewModel,
                onBack = { showSettings = false }
            )
        }

        AnimatedVisibility(
            visible = showHistory,
            enter = slideInHorizontally(
                animationSpec = AppMotion.bouncyOffset
            ) { full -> full / 5 } + fadeIn(animationSpec = tween(150)),
            exit = slideOutHorizontally(
                animationSpec = tween(220, easing = AppMotion.glide)
            ) { full -> full / 6 } + fadeOut(animationSpec = tween(140))
        ) {
            HistoryScreen(onBack = { showHistory = false })
        }
    }

    if (showNotifRationale) {
        AlertDialog(
            onDismissRequest = {
                showNotifRationale = false
                viewModel.startServer(context)
            },
            title = { Text("Keep sharing with the screen off") },
            text = {
                Text(
                    "Kineto shows one notification while the server runs. Android can " +
                        "stop the server when the screen turns off if that notification " +
                        "is hidden. You can still share if you say no."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showNotifRationale = false
                    notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }) { Text("Allow Notifications") }
            },
            dismissButton = {
                TextButton(onClick = {
                    showNotifRationale = false
                    viewModel.startServer(context)
                }) { Text("Not now") }
            }
        )
    }

    if (showActiveRefreshPrompt) {
        AlertDialog(
            onDismissRequest = { showActiveRefreshPrompt = false },
            title = { Text("Transfer active") },
            text = {
                Text(
                    "A transfer or waiting offer is active. Refresh can stop it. " +
                        "Wait until it finishes, or continue and stop it now."
                )
            },
            confirmButton = {
                RowAction(
                    text = "Refresh anyway",
                    onClick = {
                        showActiveRefreshPrompt = false
                        runRefresh(confirmed = true)
                    }
                )
            },
            dismissButton = {
                RowAction(
                    text = "Wait",
                    onClick = { showActiveRefreshPrompt = false }
                )
            }
        )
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

    if (shouldShowHttpWarning(httpsOn, httpWarningSeen)) {
        AlertDialog(
            onDismissRequest = { AppPreferences.setHttpWarningSeen(context) },
            title = { Text("Using HTTP") },
            text = { Text(HTTP_WARNING_TEXT) },
            confirmButton = {
                TextButton(onClick = { AppPreferences.setHttpWarningSeen(context) }) {
                    Text("Got it")
                }
            }
        )
    }

    TrustPromptDialog()
    CertRotationDialog()
    NearbyIncomingDialog(nearbyViewModel)
    VideoTransferDialogs()
}


/** Short age for the clipboard status line, e.g. "just now" or "2 min ago". */
private fun clipAge(at: Long): String {
    if (at <= 0L) return "just now"
    val seconds = ((System.currentTimeMillis() - at) / 1000L).coerceAtLeast(0L)
    return when {
        seconds < 45 -> "just now"
        seconds < 3600 -> "${(seconds / 60).coerceAtLeast(1)} min ago"
        seconds < 86_400 -> "${seconds / 3600} hours ago"
        else -> "${seconds / 86_400} days ago"
    }
}

/**
 * Two-way clipboard on the PC tab: one "Send clipboard" action reads the phone
 * clipboard and hands text, code or a link to the PC page. Links get smart actions
 * ("Open link" and, when the URL points at a file or image, "Save" to the queue).
 */
@Composable
private fun ClipboardCard(
    state: ClipboardState,
    serverRunning: Boolean,
    draft: String,
    link: String?,
    canSaveLink: Boolean,
    savingLink: Boolean,
    onDraftChange: (String) -> Unit,
    onSendClipboard: () -> Unit,
    onOpenLink: (String) -> Unit,
    onSaveLink: (String) -> Unit,
    autoSync: Boolean,
    onAutoSyncChange: (Boolean) -> Unit
) {
    val grouped = LocalGroupedColors.current
    val status = when {
        state.text.isBlank() ->
            if (serverRunning) "Ready to send" else "Start the server first"
        state.source == ClipboardSource.PC -> "From PC \u00b7 ${clipAge(state.updatedAtMillis)}"
        else -> "Sent to PC \u00b7 ${clipAge(state.updatedAtMillis)}"
    }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "CLIPBOARD",
            style = MaterialTheme.typography.labelSmall,
            color = grouped.onPill,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
        GroupedSurface(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = status,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (state.text.isNotBlank()) grouped.ink else grouped.onPill,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                OutlinedTextField(
                    value = draft,
                    onValueChange = onDraftChange,
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    placeholder = { Text("Text or link") },
                    minLines = 3,
                    maxLines = 5
                )

                if (link != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TonalPill(
                            text = "Open link",
                            onClick = { onOpenLink(link) },
                            compact = false,
                            modifier = Modifier.weight(1f)
                        )
                        if (canSaveLink) {
                            TonalPill(
                                text = if (savingLink) "Saving..." else "Save",
                                onClick = { onSaveLink(link) },
                                enabled = !savingLink,
                                compact = false,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                PillButton(
                    text = "Send clipboard",
                    onClick = onSendClipboard,
                    enabled = serverRunning,
                    modifier = Modifier.fillMaxWidth()
                )

                Hairline()

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = ClipboardLabels.HANDOFF_TITLE,
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            text = ClipboardLabels.HANDOFF_SUBTITLE,
                            style = MaterialTheme.typography.bodySmall,
                            color = grouped.onPill
                        )
                    }
                    MonoSwitch(checked = autoSync, onCheckedChange = onAutoSyncChange)
                }
            }
        }
    }
}

/**
 * Live text/link scratchpad shared with the PC page. Quiet collapsible card with a
 * rubber spring open/close. Typing syncs with a short pause, Copy puts the note on the
 * phone clipboard, and Clear empties both sides.
 */
@Composable
private fun ScratchpadCard(
    state: AppPreferences.ScratchpadState,
    draft: String,
    incognito: Boolean,
    serverRunning: Boolean,
    collapsed: Boolean,
    onToggleCollapsed: () -> Unit,
    onDraftChange: (String) -> Unit,
    onFocusChange: (Boolean) -> Unit,
    onCopy: () -> Unit,
    onClear: () -> Unit
) {
    val grouped = LocalGroupedColors.current
    val hasText = state.text.isNotBlank() || draft.isNotBlank()
    val status = when {
        incognito && hasText -> "Incognito \u00b7 not saved"
        incognito -> "Incognito"
        !hasText -> if (serverRunning) "Empty" else "Server off"
        state.source == AppPreferences.SCRATCHPAD_SOURCE_PC ->
            "From PC \u00b7 ${clipAge(state.updatedAtMillis)}"
        state.source == AppPreferences.SCRATCHPAD_SOURCE_PHONE ->
            "On phone \u00b7 ${clipAge(state.updatedAtMillis)}"
        else -> "Synced"
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "SCRATCHPAD",
            style = MaterialTheme.typography.labelSmall,
            color = grouped.onPill,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
        GroupedSurface(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .animateContentSize(animationSpec = AppMotion.bouncySize)
            ) {
                val headerInteraction = remember { MutableInteractionSource() }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .pressBounce(headerInteraction, pressedScale = 0.985f)
                        .clickable(
                            interactionSource = headerInteraction,
                            indication = null,
                            onClick = onToggleCollapsed
                        )
                        .semantics {
                            contentDescription = if (collapsed) {
                                "Expand Scratchpad"
                            } else {
                                "Collapse Scratchpad"
                            }
                        }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    val arrow by animateFloatAsState(
                        targetValue = if (collapsed) 0f else 90f,
                        animationSpec = AppMotion.bouncy,
                        label = "scratch-arrow"
                    )
                    Text(
                        text = "\u203a",
                        style = MaterialTheme.typography.titleMedium,
                        color = grouped.onPill,
                        modifier = Modifier.graphicsLayer { rotationZ = arrow }
                    )
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        Text(
                            text = "Scratchpad",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        if (collapsed && hasText) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .background(grouped.brand, CircleShape)
                            )
                        }
                    }
                    Text(
                        text = status,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (hasText) grouped.ink else grouped.onPill
                    )
                }

                AnimatedVisibility(
                    visible = !collapsed,
                    enter = expandVertically(AppMotion.bouncySize) + fadeIn(AppMotion.bouncy),
                    exit = shrinkVertically(AppMotion.bouncySize) + fadeOut()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Hairline()
                        OutlinedTextField(
                            value = draft,
                            onValueChange = onDraftChange,
                            modifier = Modifier
                                .fillMaxWidth()
                                .onFocusChanged { onFocusChange(it.isFocused) },
                            shape = MaterialTheme.shapes.medium,
                            placeholder = { Text("Notes and links shared live") },
                            minLines = 3,
                            maxLines = 6
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TonalPill(
                                text = "Copy",
                                onClick = onCopy,
                                enabled = hasText,
                                compact = false,
                                modifier = Modifier.weight(1f)
                            )
                            TonalPill(
                                text = "Clear",
                                onClick = onClear,
                                enabled = hasText,
                                compact = false,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Text(
                            text = if (incognito) {
                                "Incognito: stays in memory only and clears when Incognito turns off."
                            } else {
                                "Syncs live with the PC page and is saved on this phone."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = grouped.onPill
                        )
                    }
                }
            }
        }
    }
}

/** Flat Apple-style empty state shown before the first file is added. */
/** Compact progress card shared by PC and Phone tabs. */
/** Opens a completed item with its real type. File URIs go through the app FileProvider. */
internal fun openReceiptFile(context: Context, item: QueuedItem): Boolean {
    val raw = item.contentUri
    val authority = context.packageName + ".files"
    val uri = if (raw.scheme == "file") {
        val path = raw.path ?: return false
        val file = File(path)
        if (!file.exists()) return false
        // First try the FileProvider roots directly. Private outbox files live in
        // noBackupFilesDir, which FileProvider does not cover, so copy those to the
        // cache receipts folder and share that copy.
        runCatching { FileProvider.getUriForFile(context, authority, file) }.getOrNull()
            ?: runCatching {
                val dir = File(context.cacheDir, "receipts").apply { mkdirs() }
                val copy = File(dir, file.name)
                if (!copy.exists() || copy.length() != file.length()) {
                    file.copyTo(copy, overwrite = true)
                }
                FileProvider.getUriForFile(context, authority, copy)
            }.getOrNull() ?: return false
    } else {
        raw
    }
    val type = item.mimeType.takeIf { it.isNotBlank() && it != "*/*" } ?: "*/*"
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, type)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    return runCatching { context.startActivity(intent) }.isSuccess
}

/** Opens Download/Kineto/<Category> in the system Files app, with safe fallbacks. */
internal fun openReceiptFolder(context: Context, item: QueuedItem): Boolean {
    val sub = NearbyFileStore.resolveReceiveSubfolder(item.fileName, item.mimeType)
    val candidates = listOf(
        "primary:Download/Kineto/$sub",
        "primary:Download/Kineto",
        "primary:Download"
    )
    for (docId in candidates) {
        val uri = DocumentsContract.buildDocumentUri(
            "com.android.externalstorage.documents",
            docId
        )
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, DocumentsContract.Document.MIME_TYPE_DIR)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (runCatching { context.startActivity(intent) }.isSuccess) return true
    }
    val root = Uri.parse("content://com.android.externalstorage.documents/root/primary")
    val fallback = Intent(Intent.ACTION_VIEW)
        .setDataAndType(root, DocumentsContract.Document.MIME_TYPE_DIR)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return runCatching { context.startActivity(fallback) }.isSuccess
}

internal fun generateQrBitmap(text: String, size: Int): Bitmap {
    val hints = mapOf(
        EncodeHintType.MARGIN to 1,
        EncodeHintType.CHARACTER_SET to "UTF-8"
    )
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints)
    val pixels = IntArray(size * size)
    val dark = 0xFF000000.toInt()
    val light = 0xFFFFFFFF.toInt()
    for (y in 0 until size) {
        val offset = y * size
        for (x in 0 until size) {
            pixels[offset + x] = if (matrix.get(x, y)) dark else light
        }
    }
    return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
}

/** Short badge text: the five families the queue shows at a glance. */
internal fun typeBadge(kind: FileKind): String = when (kind) {
    FileKind.IMAGE -> "IMAGE"
    FileKind.VIDEO -> "VIDEO"
    FileKind.AUDIO -> "AUDIO"
    FileKind.ARCHIVE -> "ARCHIVE"
    FileKind.PDF, FileKind.DOC, FileKind.SHEET, FileKind.SLIDES, FileKind.CODE -> "DOC"
    else -> "FILE"
}

