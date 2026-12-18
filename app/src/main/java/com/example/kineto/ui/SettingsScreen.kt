package com.example.kineto.ui

import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.kineto.discovery.QuickSettingsTiles
import com.example.kineto.nearby.NearbyViewModel
import com.example.kineto.network.NetworkMonitor
import com.example.kineto.prefs.AppPreferences
import com.example.kineto.ui.components.AppleRow
import com.example.kineto.ui.components.ChevronLeft
import com.example.kineto.ui.components.GroupSection
import com.example.kineto.ui.components.Hairline
import com.example.kineto.ui.components.MonoSwitch
import com.example.kineto.ui.components.RowAction
import com.example.kineto.ui.components.pressBounce
import com.example.kineto.ui.theme.AppMotion
import com.example.kineto.ui.theme.LocalGroupedColors
import com.example.kineto.viewmodel.QueueViewModel
import kotlinx.coroutines.delay

/**
 * Calm Apple-style settings: short one-line rows inside quiet #111111 blocks, 0.5 dp
 * hairlines between rows and a single white ink for actions. Every switch and action
 * keeps its original behaviour; only the layout is new.
 */
@Composable
internal fun SettingsScreen(
    nearby: NearbyViewModel,
    queue: QueueViewModel,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val grouped = LocalGroupedColors.current

    val displayName by nearby.displayName.collectAsState()
    val visible by nearby.isAdvertising.collectAsState()
    val autoAccept by nearby.autoAccept.collectAsState()
    val skipIdentical by nearby.skipIdenticalFiles.collectAsState()
    val autoHide by nearby.autoHideVisible.collectAsState()
    val trusted by nearby.trustedPeers.collectAsState()
    val trustedDevices by AppPreferences.trustedDevices.collectAsState()
    val trustedDevicesCollapsed by AppPreferences.trustedDevicesCollapsed.collectAsState()
    val autoOrganize by AppPreferences.autoOrganizeFiles.collectAsState()
    val incognito by AppPreferences.incognitoMode.collectAsState()
    val overlayAnimation by AppPreferences.overlayAnimation.collectAsState()
    val reduceMotion by AppPreferences.reduceMotion.collectAsState()
    val forceDark by AppPreferences.forceDark.collectAsState()
    val saveTree by AppPreferences.saveTreeUri.collectAsState()

    val keepAfterDownload by queue.keepAfterDownload.collectAsState()
    val useHttps by queue.useHttps.collectAsState()
    val clipboardHandoff by AppPreferences.clipboardHandoff.collectAsState()
    val certFingerprint by AppPreferences.certFingerprint.collectAsState()
    val running by queue.isServerRunning.collectAsState()
    val status by queue.connectionStatus.collectAsState()
    // Read useHttps here so the link row updates the moment the switch moves.
    val serverUrl = queue.serverUrl(status, useHttps)

    var showNameEditor by remember { mutableStateOf(false) }
    var nameDraft by remember { mutableStateOf("") }
    val folderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            nearby.setSaveTree(context, uri)
        }
    }
    var tick by remember { mutableStateOf(0) }
    var pendingAction by remember { mutableStateOf<(() -> Unit)?>(null) }

    BackHandler { onBack() }
    LaunchedEffect(Unit) { AppPreferences.ensureLoaded(context) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1500)
            tick++
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val action = pendingAction
        pendingAction = null
        if (grants.isNotEmpty() && grants.values.all { it }) {
            action?.invoke()
        } else {
            nearby.showMessage("Nearby permissions are required to find other phones.")
        }
    }

    val bluetoothLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val action = pendingAction
        pendingAction = null
        if (result.resultCode == Activity.RESULT_OK) {
            action?.invoke()
        } else {
            nearby.showMessage("Bluetooth must be on to use Nearby sharing.")
        }
    }

    fun withPermissions(action: () -> Unit) {
        val missing = missingNearbyPermissions(context)
        if (missing.isEmpty()) {
            action()
        } else {
            pendingAction = action
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    fun withBluetooth(action: () -> Unit) {
        val on = runCatching {
            (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)
                ?.adapter
                ?.isEnabled
        }.getOrNull() ?: false
        if (on) {
            action()
        } else {
            pendingAction = action
            bluetoothLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
        }
    }

    fun copy(text: String, label: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(grouped.page)
            .statusBarsPadding()
    ) {
        // Large title with a back chevron that gives way under the thumb.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = 20.dp, top = 8.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val backInteraction = remember { MutableInteractionSource() }
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .pressBounce(backInteraction, pressedScale = 0.85f)
                    .clickable(
                        interactionSource = backInteraction,
                        indication = null,
                        onClick = onBack
                    )
                    .semantics { contentDescription = "Back" },
                contentAlignment = Alignment.Center
            ) {
                ChevronLeft(color = grouped.onPill)
            }
            Text(
                text = "Settings",
                style = MaterialTheme.typography.displayLarge,
                modifier = Modifier.weight(1f)
            )
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp)
        ) {
            // ---------------------------------------------------------- this phone
            item {
                GroupSection(title = "THIS PHONE") {
                    AppleRow {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = localName(displayName),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        RowAction(
                            text = "Edit",
                            onClick = {
                                nameDraft = displayName
                                showNameEditor = true
                            }
                        )
                    }
                }
            }

            // ---------------------------------------------------------- appearance
            item {
                GroupSection(title = "APPEARANCE") {
                    SettingsSwitchRow(
                        title = "Dark theme",
                        subtitle = "OLED black. Off follows the phone setting.",
                        checked = forceDark,
                        onCheckedChange = { AppPreferences.setForceDark(context, it) }
                    )
                    HorizontalDivider(thickness = 0.5.dp, color = Color(0xFF2C2C2E))
                    SettingsSwitchRow(
                        title = "Reduce motion",
                        subtitle = null,
                        checked = reduceMotion,
                        onCheckedChange = { AppPreferences.setReduceMotion(context, it) }
                    )
                    HorizontalDivider(thickness = 0.5.dp, color = Color(0xFF2C2C2E))
                    SettingsSwitchRow(
                        title = "Animate over other apps",
                        subtitle = null,
                        checked = overlayAnimation,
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
                }
            }

            // ---------------------------------------------------------- phone to phone
            item {
                GroupSection(title = "PHONE TO PHONE") {
                    SettingsSwitchRow(
                        title = "Visible now",
                        subtitle = null,
                        checked = visible,
                        onCheckedChange = { enabled ->
                            if (enabled) {
                                withPermissions {
                                    withBluetooth { nearby.setVisible(context, true) }
                                }
                            } else {
                                nearby.setVisible(context, false)
                            }
                        }
                    )
                    HorizontalDivider(thickness = 0.5.dp, color = Color(0xFF2C2C2E))
                    SettingsSwitchRow(
                        title = "Always accept",
                        subtitle = "Only for phones you accepted before",
                        checked = autoAccept,
                        onCheckedChange = { nearby.setAutoAccept(context, it) }
                    )
                    HorizontalDivider(thickness = 0.5.dp, color = Color(0xFF2C2C2E))
                    SettingsSwitchRow(
                        title = "Hide when idle",
                        subtitle = "After 5 minutes without a transfer",
                        checked = autoHide,
                        onCheckedChange = { nearby.setAutoHideVisible(context, it) }
                    )
                    HorizontalDivider(thickness = 0.5.dp, color = Color(0xFF2C2C2E))
                    SettingsSwitchRow(
                        title = "Skip identical copies",
                        subtitle = null,
                        checked = skipIdentical,
                        onCheckedChange = { nearby.setSkipIdenticalFiles(context, it) }
                    )
                }
            }

            // ---------------------------------------------------------- received files
            item {
                GroupSection(title = "RECEIVED FILES") {
                    AppleRow {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = "Save folder",
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = when {
                                    saveTree != null -> "A folder you picked"
                                    autoOrganize -> "Downloads/Kineto · sorted by type"
                                    else -> "Downloads/Kineto"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = grouped.onPill,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (saveTree != null) {
                            RowAction(
                                text = "Reset",
                                onClick = { nearby.setSaveTree(context, null) }
                            )
                        }
                        RowAction(
                            text = "Choose",
                            onClick = { folderLauncher.launch(null) }
                        )
                    }
                    HorizontalDivider(thickness = 0.5.dp, color = Color(0xFF2C2C2E))
                    SettingsSwitchRow(
                        title = "Auto-organize",
                        subtitle = "Photos, Videos, Audio, Documents, Archives, APKs, Other",
                        checked = autoOrganize,
                        onCheckedChange = { AppPreferences.setAutoOrganizeFiles(context, it) }
                    )
                }
            }

            // ---------------------------------------------------------- privacy
            item {
                GroupSection(title = "PRIVACY") {
                    SettingsSwitchRow(
                        title = "Incognito mode",
                        subtitle = "Nothing is saved to history, scratchpad or thumbnails",
                        checked = incognito,
                        onCheckedChange = { AppPreferences.setIncognitoMode(context, it) }
                    )
                }
            }

            // ---------------------------------------------------------- trusted devices
            item {
                val legacyNames = trusted.filterNot { name ->
                    trustedDevices.any { it.name.equals(name, ignoreCase = true) }
                }
                val totalTrusted = trustedDevices.size + legacyNames.size
                val expandInteraction = remember { MutableInteractionSource() }
                GroupSection(title = "TRUSTED DEVICES") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .animateContentSize(animationSpec = AppMotion.bouncySize)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .pressBounce(expandInteraction, pressedScale = 0.985f)
                                .clickable(
                                    interactionSource = expandInteraction,
                                    indication = null
                                ) {
                                    AppPreferences.setTrustedDevicesCollapsed(
                                        context,
                                        !trustedDevicesCollapsed
                                    )
                                }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val arrow by animateFloatAsState(
                                targetValue = if (trustedDevicesCollapsed) 0f else 90f,
                                animationSpec = AppMotion.bouncy,
                                label = "trusted-arrow"
                            )
                            Text(
                                text = "\u203a",
                                style = MaterialTheme.typography.titleMedium,
                                color = grouped.onPill,
                                modifier = Modifier.graphicsLayer { rotationZ = arrow }
                            )
                            Spacer(modifier = Modifier.size(10.dp))
                            Text(
                                text = "Allowed phones and PCs",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = totalTrusted.toString(),
                                style = MaterialTheme.typography.bodyMedium,
                                fontFamily = FontFamily.Monospace,
                                color = grouped.onPill
                            )
                        }
                        AnimatedVisibility(
                            visible = !trustedDevicesCollapsed,
                            enter = fadeIn(AppMotion.bouncy) + androidx.compose.animation.expandVertically(AppMotion.bouncySize),
                            exit = fadeOut() + androidx.compose.animation.shrinkVertically(AppMotion.bouncySize)
                        ) {
                            Column {
                                if (totalTrusted == 0) {
                                    Hairline()
                                    Text(
                                        text = "None yet. A new phone or PC asks once.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = grouped.onPill,
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)
                                    )
                                }
                                trustedDevices.forEach { device ->
                                    Hairline()
                                    AppleRow {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = device.name,
                                                style = MaterialTheme.typography.bodyMedium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = if (device.kind == AppPreferences.DEVICE_KIND_PC) {
                                                    "PC browser"
                                                } else {
                                                    "Phone"
                                                },
                                                style = MaterialTheme.typography.bodySmall,
                                                color = grouped.onPill
                                            )
                                        }
                                        RowAction(
                                            text = "Remove",
                                            onClick = {
                                                AppPreferences.removeTrustedDevice(context, device.id)
                                            }
                                        )
                                    }
                                }
                                legacyNames.forEach { name ->
                                    Hairline()
                                    AppleRow {
                                        Text(
                                            text = name,
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        RowAction(
                                            text = "Remove",
                                            onClick = {
                                                AppPreferences.removeTrustedPeer(context, name)
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // ---------------------------------------------------------- PC browser
            item {
                GroupSection(title = "PC BROWSER") {
                    AppleRow {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (running) grouped.brand else grouped.onPill
                                        )
                                )
                                Text(
                                    text = if (running) "Server on" else "Server off",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                            Text(
                                text = serverUrl ?: "No network address yet",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = grouped.onPill,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        RowAction(
                            text = if (running) "Stop" else "Start",
                            onClick = {
                                if (running) queue.stopServer(context)
                                else queue.startServer(context)
                            }
                        )
                    }
                    HorizontalDivider(thickness = 0.5.dp, color = Color(0xFF2C2C2E))
                    SettingsSwitchRow(
                        title = "Keep files after download",
                        subtitle = null,
                        checked = keepAfterDownload,
                        onCheckedChange = { queue.setKeepAfterDownload(context, it) }
                    )
                    HorizontalDivider(thickness = 0.5.dp, color = Color(0xFF2C2C2E))
                    SettingsSwitchRow(
                        title = "Use HTTPS",
                        subtitle = "The browser warns until you trust the phone certificate",
                        checked = useHttps,
                        onCheckedChange = { queue.setUseHttps(context, it) }
                    )
                    HorizontalDivider(thickness = 0.5.dp, color = Color(0xFF2C2C2E))
                    SettingsSwitchRow(
                        title = "Clipboard handoff",
                        subtitle = "Pick up copied text when Kineto opens",
                        checked = clipboardHandoff,
                        onCheckedChange = { AppPreferences.setClipboardHandoff(context, it) }
                    )
                    HorizontalDivider(thickness = 0.5.dp, color = Color(0xFF2C2C2E))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = if (useHttps) {
                                "On the PC: open the HTTPS link and install /kineto.crt once."
                            } else {
                                "USB tethering or adb reverse tcp:8080 tcp:8080 gives the PC a route."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = grouped.onPill
                        )
                        if (useHttps && certFingerprint.isNotBlank()) {
                            Text(
                                text = certFingerprint,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = grouped.onPill,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            RowAction(
                                text = "Copy fingerprint",
                                onClick = { copy(certFingerprint, "Fingerprint") },
                                modifier = Modifier.padding(start = 0.dp)
                            )
                        }
                        RowAction(
                            text = "USB tethering settings",
                            onClick = {
                                NetworkMonitor(context.applicationContext).openTetheringSettings()
                            },
                            modifier = Modifier.padding(start = 0.dp)
                        )
                    }
                }
            }

            // ---------------------------------------------------------- readiness
            item {
                GroupSection(title = "READINESS") {
                    val diagnostics = remember(tick) { diagnosticsFor(context) }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                    ) {
                        SetupStatusRow(
                            title = "Nearby permissions",
                            detail = if (diagnostics.permissionsOk) "Granted" else "Missing",
                            ok = diagnostics.permissionsOk,
                            actionLabel = if (diagnostics.permissionsOk) null else "Grant",
                            onAction = if (diagnostics.permissionsOk) null else ({
                                withPermissions { }
                            })
                        )
                        SetupStatusRow(
                            title = "Bluetooth",
                            detail = if (diagnostics.bluetoothOk) "On" else "Off",
                            ok = diagnostics.bluetoothOk,
                            actionLabel = if (diagnostics.bluetoothOk) null else "Turn on",
                            onAction = if (diagnostics.bluetoothOk) null else ({
                                withBluetooth { }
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
                }
            }

            // ---------------------------------------------------------- quick settings
            if (QuickSettingsTiles.isAddSupported()) {
                item {
                    GroupSection(title = "QUICK SETTINGS") {
                        AppleRow {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Tiles", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    text = "Receiving and Server",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = grouped.onPill
                                )
                            }
                            RowAction(
                                text = "Add both",
                                onClick = { QuickSettingsTiles.requestAddBoth(context) }
                            )
                        }
                    }
                }
            }

            // ---------------------------------------------------------- about
            item {
                GroupSection(title = "ABOUT") {
                    AppleRow {
                        Text(
                            text = "Version",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = versionName(context),
                            style = MaterialTheme.typography.bodyMedium,
                            fontFamily = FontFamily.Monospace,
                            color = grouped.onPill
                        )
                    }
                    HorizontalDivider(thickness = 0.5.dp, color = Color(0xFF2C2C2E))
                    AppleRow {
                        Text(
                            text = "Received files land in Downloads/Kineto.",
                            style = MaterialTheme.typography.bodySmall,
                            color = grouped.onPill
                        )
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(8.dp)) }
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
                        text = "Leave empty to use the phone model.",
                        style = MaterialTheme.typography.bodySmall,
                        color = grouped.onPill
                    )
                }
            },
            confirmButton = {
                RowAction(
                    text = "Save",
                    onClick = {
                        nearby.renameSelf(context, nameDraft)
                        showNameEditor = false
                    }
                )
            },
            dismissButton = {
                RowAction(
                    text = "Cancel",
                    onClick = { showNameEditor = false }
                )
            }
        )
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val grouped = LocalGroupedColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp)
                .wrapContentHeight(),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = grouped.onPill
                )
            }
        }
        MonoSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

private fun versionName(context: Context): String = runCatching {
    context.packageManager.getPackageInfo(context.packageName, 0).versionName
}.getOrNull() ?: "1.1"
