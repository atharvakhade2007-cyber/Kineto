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
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.example.kineto.BuildConfig
import com.example.kineto.R
import com.example.kineto.clipboard.ClipboardHandoff
import com.example.kineto.clipboard.ClipboardSource
import com.example.kineto.clipboard.ClipboardState
import com.example.kineto.model.QueuedItem
import com.example.kineto.nearby.NearbyViewModel
import com.example.kineto.network.LanInbox
import com.example.kineto.network.NetworkMonitor
import com.example.kineto.prefs.AppPreferences
import com.example.kineto.ui.components.FileKind
import com.example.kineto.ui.components.FilePreviewDialog
import com.example.kineto.ui.components.FileThumbSurface
import com.example.kineto.ui.components.FileTypeMark
import com.example.kineto.ui.components.GearIcon
import com.example.kineto.ui.components.GroupedSurface
import com.example.kineto.ui.components.SegmentedTabs
import com.example.kineto.ui.components.fileKindFor
import com.example.kineto.ui.components.glyphColors
import com.example.kineto.ui.theme.AppMotion
import com.example.kineto.ui.theme.CobaltHover
import com.example.kineto.ui.theme.CoolSlate
import com.example.kineto.ui.theme.LocalGroupedColors
import com.example.kineto.ui.theme.NavyAccent
import com.example.kineto.viewmodel.QueueViewModel
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.delay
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
    val grouped = LocalGroupedColors.current
    val haptics = LocalHapticFeedback.current
    val queue by viewModel.queue.collectAsState()
    val status by viewModel.connectionStatus.collectAsState()
    val pin by viewModel.sessionPin.collectAsState()
    val running by viewModel.isServerRunning.collectAsState()
    val usbConnected by viewModel.usbConnected.collectAsState()
    val clipState by ClipboardHandoff.state.collectAsState()
    val autoSync by AppPreferences.clipboardHandoff.collectAsState()
    val incognito by AppPreferences.incognitoMode.collectAsState()
    val scratchpad by AppPreferences.scratchpad.collectAsState()

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var previewItem by remember { mutableStateOf<QueuedItem?>(null) }
    var selecting by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var query by remember { mutableStateOf("") }
    val visibleQueue = remember(queue, query) {
        if (query.isBlank()) queue
        else queue.filter { it.fileName.contains(query.trim(), ignoreCase = true) }
    }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var showNotifRationale by remember { mutableStateOf(false) }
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
    LaunchedEffect(scratchpad.version) {
        if (!scratchFocused && !scratchDirty) scratchDraft = scratchpad.text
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
    val pagerState = rememberPagerState(initialPage = MODE_PC) { 2 }
    val nearbyViewModel = remember { NearbyViewModel() }
    val activePort by LanInbox.activePortFlow.collectAsState()

    // Opening the PC browser tab always brings the local server up and refreshes the
    // LAN address, so the shown URL works right away. Poll while the tab is visible:
    // turning on a hotspot does not always change the phone's default network, so a
    // callback alone can miss a Wi-Fi <-> hotspot switch.
    LaunchedEffect(pagerState.currentPage) {
        if (pagerState.currentPage == MODE_PC) {
            viewModel.refreshConnection(context)
            // Send START even when already running, so the service records that the
            // PC page was requested and serves it over Wi-Fi or hotspot.
            viewModel.startServer(context)
            while (true) {
                kotlinx.coroutines.delay(2_000L)
                viewModel.refreshConnection(context)
            }
        }
    }

    val serverUrl = viewModel.serverUrl(status, httpPort = activePort)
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
        // The server runs with or without the notification. The notification only
        // keeps it alive while the screen is off, so a "no" still starts sharing.
        viewModel.startServer(context)
    }

    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNullOrEmpty()) return@rememberLauncherForActivityResult
        uris.forEach { uri -> viewModel.enqueue(context, uri, null) }
        scope.launch {
            snackbarHostState.showSnackbar(
                if (uris.size == 1) "1 file queued" else "${uris.size} files queued"
            )
        }
    }

    fun feedback() {
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
    }

    fun copy(text: String, label: String) {
        feedback()
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
        scope.launch { snackbarHostState.showSnackbar("$label copied") }
    }

    val startServer: () -> Unit = {
        feedback()
        if (needsNotificationPermission) {
            showNotifRationale = true
        } else {
            viewModel.startServer(context)
            scope.launch { snackbarHostState.showSnackbar("Server starting...") }
        }
    }

    val stopServer: () -> Unit = {
        feedback()
        viewModel.stopServer(context)
        scope.launch { snackbarHostState.showSnackbar("Server stopped") }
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
                // ------------------------------------------------------------ header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 10.dp, top = 10.dp, bottom = 4.dp),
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
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(color = grouped.cardSoft, shape = CircleShape) {
                        Text(
                            text = "v${BuildConfig.VERSION_NAME}",
                            style = MaterialTheme.typography.labelSmall,
                            color = CoolSlate,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    // Quick Incognito chip: tap to toggle the same switch as Settings.
                    Surface(
                        color = if (incognito) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            grouped.cardSoft
                        },
                        contentColor = if (incognito) {
                            MaterialTheme.colorScheme.onPrimary
                        } else {
                            CoolSlate
                        },
                        shape = CircleShape,
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable {
                                feedback()
                                AppPreferences.setIncognitoMode(context, !incognito)
                            }
                            .semantics {
                                contentDescription = if (incognito) {
                                    "Incognito mode on"
                                } else {
                                    "Incognito mode off"
                                }
                            }
                    ) {
                        Text(
                            text = "Incognito",
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                    Spacer(modifier = Modifier.weight(1f))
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
                                StatusHeroCard(
                                    running = running,
                                    status = status,
                                    usbConnected = usbConnected,
                                    serverUrl = serverUrl,
                                    pin = pin,
                                    onStart = startServer,
                                    onStop = stopServer,
                                    onCopyUrl = { pairUrl?.let { copy(it, "Link") } },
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
                                    onCopyPin = { copy(pin, "PIN") },
                                    onOpenTethering = {
                                        feedback()
                                        NetworkMonitor(context.applicationContext)
                                            .openTetheringSettings()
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
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (queue.isNotEmpty()) {
                                            Surface(
                                                color = MaterialTheme.colorScheme.secondaryContainer,
                                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                                shape = CircleShape
                                            ) {
                                                Text(
                                                    text = queue.size.toString(),
                                                    style = MaterialTheme.typography.labelLarge,
                                                    modifier = Modifier.padding(
                                                        horizontal = 12.dp,
                                                        vertical = 4.dp
                                                    )
                                                )
                                            }
                                            if (selecting) {
                                                TextButton(onClick = {
                                                    selectedIds =
                                                        if (selectedIds.size == visibleQueue.size) {
                                                            emptySet()
                                                        } else {
                                                            visibleQueue.map { it.id }.toSet()
                                                        }
                                                }) {
                                                    Text(
                                                        if (selectedIds.size == visibleQueue.size) "None"
                                                        else "All"
                                                    )
                                                }
                                            }
                                            TextButton(onClick = {
                                                selecting = !selecting
                                                if (!selecting) selectedIds = emptySet()
                                            }) {
                                                Text(if (selecting) "Done" else "Select")
                                            }
                                            if (!selecting) {
                                                TextButton(onClick = {
                                                    feedback()
                                                    viewModel.clearQueue()
                                                    scope.launch {
                                                        snackbarHostState.showSnackbar("Queue cleared")
                                                    }
                                                }) {
                                                    Text(
                                                        text = "Clear all",
                                                        color = MaterialTheme.colorScheme.error
                                                    )
                                                }
                                            }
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
                                                TextButton(onClick = { query = "" }) {
                                                    Text("Clear")
                                                }
                                            }
                                        }
                                    )
                                }
                            }

                            if (queue.isEmpty()) {
                                item { EmptyQueueCard(onPickFiles = { filePicker.launch(arrayOf("*/*")) }) }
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
                                if (selecting && selectedIds.isNotEmpty()) {
                                    item {
                                        Button(
                                            onClick = {
                                                feedback()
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
                                    }
                                }
                            }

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
                                        if (value.isBlank()) {
                                            scope.launch {
                                                snackbarHostState.showSnackbar(
                                                    "Copy some text or a link first"
                                                )
                                            }
                                        } else {
                                            feedback()
                                            ClipboardHandoff.updateFromPhone(value)
                                            clipEditing = false
                                            clipDraft = ClipboardHandoff.state.value.text
                                            val sentLink = ClipboardHandoff.normalizeLink(value)
                                            scope.launch {
                                                snackbarHostState.showSnackbar(
                                                    if (sentLink != null) {
                                                        "Link sent to the PC page"
                                                    } else {
                                                        "Sent to the PC page"
                                                    }
                                                )
                                            }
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
                                        }.onFailure {
                                            scope.launch {
                                                snackbarHostState.showSnackbar(
                                                    "No browser can open that link"
                                                )
                                            }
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
                                                        saved.mimeType
                                                    )
                                                    snackbarHostState.showSnackbar(
                                                        "Saved ${saved.fileName} and added it to the queue"
                                                    )
                                                }.onFailure { error ->
                                                    snackbarHostState.showSnackbar(
                                                        "Could not save the link: " +
                                                            (error.message ?: "download failed")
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

                            item {
                                ScratchpadCard(
                                    state = scratchpad,
                                    draft = scratchDraft,
                                    incognito = incognito,
                                    serverRunning = running,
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
                                        if (text.isBlank()) {
                                            scope.launch {
                                                snackbarHostState.showSnackbar(
                                                    "Scratchpad is empty"
                                                )
                                            }
                                        } else {
                                            copy(text, "Scratchpad")
                                        }
                                    },
                                    onClear = {
                                        feedback()
                                        scratchDirty = false
                                        scratchDraft = ""
                                        AppPreferences.clearScratchpad(context)
                                        scope.launch {
                                            snackbarHostState.showSnackbar(
                                                "Scratchpad cleared"
                                            )
                                        }
                                    }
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

    val shownPreview = previewItem
    if (shownPreview != null) {
        FilePreviewDialog(
            uri = shownPreview.contentUri,
            mimeType = shownPreview.mimeType,
            fileName = shownPreview.fileName,
            onDismiss = { previewItem = null }
        )
    }

    TrustPromptDialog()
    NearbyIncomingDialog(nearbyViewModel)
}

/**
 * The one card at the top of the PC tab. It has three faces: waiting to start, live with
 * the link, PIN and QR code, and a cable hint when tethering is still off.
 */
@Composable
private fun StatusHeroCard(
    running: Boolean,
    status: NetworkMonitor.ConnectionStatus,
    usbConnected: Boolean,
    serverUrl: String?,
    pin: String,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onCopyUrl: () -> Unit,
    onShareLink: () -> Unit,
    onCopyPin: () -> Unit,
    onOpenTethering: () -> Unit
) {
    val grouped = LocalGroupedColors.current
    val qrBitmap = remember(serverUrl) {
        serverUrl?.let { runCatching { generateQrBitmap(it, 720) }.getOrNull() }
    }
    val interfaceLabel = when {
        status.isUsbTethering -> "USB Tethering"
        status.isConnected -> "Wi-Fi LAN"
        else -> "No network"
    }

    GroupedSurface(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (!running) {
                // State A: the server is stopped, so offer one clear action.
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(12.dp)
                            .background(MaterialTheme.colorScheme.onSurfaceVariant, CircleShape)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Ready to Share",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Select files below and start the local server",
                            style = MaterialTheme.typography.bodySmall,
                            color = CoolSlate
                        )
                    }
                }
                Button(
                    onClick = onStart,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 50.dp)
                ) {
                    Text("Start Server")
                }
            } else {
                // State B: live, with the link, the PIN and a scan-to-open code.
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    ServerHeartbeat(running = true)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Server running",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = if (serverUrl != null) {
                                "Ready for your PC"
                            } else {
                                "Waiting for a local network"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = CoolSlate
                        )
                    }
                    TextButton(onClick = onStop) { Text("Stop") }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    StatusPill(text = interfaceLabel, active = status.isConnected)
                    status.ipAddress?.let { ip ->
                        Text(
                            text = ip,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = CoolSlate,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (serverUrl != null) {
                    Surface(
                        color = grouped.cardSoft,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.medium)
                            .clickable(onClick = onCopyUrl)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = serverUrl,
                                style = MaterialTheme.typography.titleSmall,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "Copy",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = onShareLink,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 44.dp)
                        ) { Text("Share Link") }
                        OutlinedButton(
                            onClick = onCopyUrl,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 44.dp)
                        ) { Text("Copy Link") }
                    }
                }

                // Session PIN: the largest thing on the page, because it is what the
                // user reads and types on the PC.
                Surface(color = NavyAccent, shape = RoundedCornerShape(18.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Session PIN",
                                style = MaterialTheme.typography.labelMedium,
                                color = CoolSlate
                            )
                            Text(
                                text = pin,
                                fontSize = 38.sp,
                                letterSpacing = 8.sp,
                                lineHeight = 44.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                color = CobaltHover
                            )
                        }
                        Button(
                            onClick = onCopyPin,
                            modifier = Modifier.heightIn(min = 40.dp)
                        ) { Text("Copy PIN") }
                    }
                }

                if (qrBitmap != null) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Surface(color = Color.White, shape = RoundedCornerShape(16.dp)) {
                            Image(
                                bitmap = qrBitmap.asImageBitmap(),
                                contentDescription = "QR code that opens the Kineto PC page",
                                modifier = Modifier
                                    .padding(10.dp)
                                    .size(180.dp)
                            )
                        }
                        Text(
                            text = "Scan the code, then approve this PC on your phone in one tap. No PIN to type.",
                            style = MaterialTheme.typography.bodySmall,
                            color = CoolSlate,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }

            // State C: a cable is in but the PC still has no route to this phone.
            if (usbConnected && !status.isUsbTethering) {
                HorizontalDivider()
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .background(MaterialTheme.colorScheme.primary, CircleShape)
                        )
                        Text(
                            text = "USB cable connected",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Text(
                        text = "Your PC cannot reach this phone over the cable until USB " +
                            "tethering is on.",
                        style = MaterialTheme.typography.bodySmall,
                        color = CoolSlate
                    )
                    OutlinedButton(
                        onClick = onOpenTethering,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 46.dp)
                    ) { Text("Enable USB Tethering") }
                }
            }
        }
    }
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
    val status = when {
        state.text.isBlank() ->
            if (serverRunning) "Ready to send" else "Start the server first"
        state.source == ClipboardSource.PC -> "From PC \u00b7 ${clipAge(state.updatedAtMillis)}"
        else -> "Sent to PC \u00b7 ${clipAge(state.updatedAtMillis)}"
    }
    GroupedSurface(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Clipboard",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                StatusPill(text = status, active = state.text.isNotBlank())
            }

            OutlinedTextField(
                value = draft,
                onValueChange = onDraftChange,
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("Type, paste or copy text or a link") },
                minLines = 3,
                maxLines = 5
            )

            if (link != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { onOpenLink(link) },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 44.dp)
                    ) { Text("Open link") }
                    if (canSaveLink) {
                        OutlinedButton(
                            onClick = { onSaveLink(link) },
                            enabled = !savingLink,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 44.dp)
                        ) { Text(if (savingLink) "Saving..." else "Save") }
                    }
                }
            }

            Button(
                onClick = onSendClipboard,
                enabled = serverRunning,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 46.dp)
            ) { Text("Send clipboard") }

            HorizontalDivider()

            SettingRow(
                title = "Auto-sync when app opens",
                subtitle = "Reads the phone clipboard when Kineto comes to the front",
                checked = autoSync,
                onCheckedChange = onAutoSyncChange
            )

            Text(
                text = "Plain text and code go to the PC clipboard box; links get Open link " +
                    "and Save when they point at a file or image. Text sent from the PC " +
                    "copies straight to your phone.",
                style = MaterialTheme.typography.bodySmall,
                color = CoolSlate
            )
        }
    }
}

/**
 * Live text/link scratchpad shared with the PC page. Typing syncs with a short pause,
 * Copy puts the note on the phone clipboard, and Clear empties both sides.
 */
@Composable
private fun ScratchpadCard(
    state: AppPreferences.ScratchpadState,
    draft: String,
    incognito: Boolean,
    serverRunning: Boolean,
    onDraftChange: (String) -> Unit,
    onFocusChange: (Boolean) -> Unit,
    onCopy: () -> Unit,
    onClear: () -> Unit
) {
    val status = when {
        incognito && (state.text.isNotBlank() || draft.isNotBlank()) ->
            "Incognito \u00b7 not saved"
        incognito -> "Incognito"
        state.text.isBlank() && draft.isBlank() ->
            if (serverRunning) "Empty" else "Server off"
        state.source == AppPreferences.SCRATCHPAD_SOURCE_PC ->
            "From PC \u00b7 ${clipAge(state.updatedAtMillis)}"
        state.source == AppPreferences.SCRATCHPAD_SOURCE_PHONE ->
            "On phone \u00b7 ${clipAge(state.updatedAtMillis)}"
        else -> "Synced"
    }

    GroupedSurface(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Scratchpad",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                StatusPill(
                    text = status,
                    active = state.text.isNotBlank() || draft.isNotBlank()
                )
            }

            OutlinedTextField(
                value = draft,
                onValueChange = onDraftChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { onFocusChange(it.isFocused) },
                placeholder = { Text("Notes and links shared live between phone and PC") },
                minLines = 3,
                maxLines = 6
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onCopy,
                    enabled = state.text.isNotBlank() || draft.isNotBlank(),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 44.dp)
                ) { Text("Copy") }
                OutlinedButton(
                    onClick = onClear,
                    enabled = state.text.isNotBlank() || draft.isNotBlank(),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 44.dp)
                ) { Text("Clear") }
            }

            Text(
                text = if (incognito) {
                    "Incognito mode is on: the scratchpad stays in memory only and is " +
                        "cleared when Incognito turns off."
                } else {
                    "Changes sync live with the Scratchpad on the PC page and are saved " +
                        "on this phone."
                },
                style = MaterialTheme.typography.bodySmall,
                color = CoolSlate
            )
        }
    }
}

/** A label, a one-line reason and a switch, used by the clipboard card. */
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

/** A small capsule for the network type: Wi-Fi LAN, USB Tethering or none. */
@Composable
private fun StatusPill(text: String, active: Boolean) {
    Surface(
        color = if (active) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        },
        contentColor = if (active) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        shape = CircleShape
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}

/** The dashed card that shows before the first file is added. */
@Composable
private fun EmptyQueueCard(onPickFiles: () -> Unit) {
    val grouped = LocalGroupedColors.current
    val radius = 22.dp
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(radius))
            .background(grouped.card)
            .drawBehind {
                drawRoundRect(
                    color = grouped.hairline,
                    cornerRadius = CornerRadius(radius.toPx(), radius.toPx()),
                    style = Stroke(
                        width = 1.4.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(
                            floatArrayOf(10.dp.toPx(), 8.dp.toPx())
                        )
                    )
                )
            }
            .padding(horizontal = 20.dp, vertical = 30.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        FileTypeMark(
            mimeType = "application/octet-stream",
            color = CobaltHover,
            modifier = Modifier.size(36.dp)
        )
        Text(
            text = "No files queued yet",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            text = "Share a file from any app, or pick files here to start.",
            style = MaterialTheme.typography.bodySmall,
            color = CoolSlate,
            textAlign = TextAlign.Center
        )
        Button(
            onClick = onPickFiles,
            modifier = Modifier.heightIn(min = 46.dp)
        ) { Text("Select Files to Share") }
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
    val kind = fileKindFor(item.mimeType, item.fileName)
    val badgeColor = glyphColors(kind).first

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
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        color = badgeColor.copy(alpha = 0.18f),
                        contentColor = badgeColor,
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = typeBadge(kind),
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.6.sp,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                        )
                    }
                    Text(
                        text = humanSize(item.sizeBytes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            StatusChip(status = item.status)
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .semantics { contentDescription = "Remove ${item.fileName}" }
                    .clickable(onClick = onRemove),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "\u00d7",
                    fontSize = 18.sp,
                    lineHeight = 18.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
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
                    text = "Approve this PC on the phone in one tap. PIN $pin is only a backup.",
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
    val dark = 0xFF0A1128.toInt()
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
private fun typeBadge(kind: FileKind): String = when (kind) {
    FileKind.IMAGE -> "IMAGE"
    FileKind.VIDEO -> "VIDEO"
    FileKind.AUDIO -> "AUDIO"
    FileKind.ARCHIVE -> "ARCHIVE"
    FileKind.PDF, FileKind.DOC, FileKind.SHEET, FileKind.SLIDES, FileKind.CODE -> "DOC"
    else -> "FILE"
}

private fun humanSize(bytes: Long): String = when {
    bytes <= 0 -> "unknown size"
    bytes >= 1_000_000_000 -> "%.1f GB".format(bytes / 1_000_000_000.0)
    bytes >= 1_000_000 -> "%.1f MB".format(bytes / 1_000_000.0)
    bytes >= 1_000 -> "%.0f KB".format(bytes / 1_000.0)
    else -> "$bytes B"
}
