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
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.kineto.discovery.QuickSettingsTiles
import com.example.kineto.nearby.NearbyViewModel
import com.example.kineto.network.NetworkMonitor
import com.example.kineto.prefs.AppPreferences
import com.example.kineto.ui.components.ChevronLeft
import com.example.kineto.ui.components.GroupedCard
import com.example.kineto.ui.components.GroupedSurface
import com.example.kineto.ui.components.SectionLabel
import com.example.kineto.ui.theme.LocalGroupedColors
import com.example.kineto.viewmodel.QueueViewModel
import kotlinx.coroutines.delay

/**
 * One place for every setting: the phone's name, phone-to-phone switches, the PC server,
 * the readiness checks and the tile shortcut. Opened from the gear in the app header.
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
        Toast.makeText(context, "$label copied", Toast.LENGTH_SHORT).show()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(grouped.page)
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = 20.dp, top = 10.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .clickable { onBack() },
                contentAlignment = Alignment.Center
            ) {
                ChevronLeft(color = grouped.onPill)
            }
            Text(
                text = "Settings",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                GroupedCard {
                    SectionLabel("This phone")
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(localName(displayName), style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = "The name nearby phones see",
                                style = MaterialTheme.typography.bodySmall,
                                color = grouped.onPill
                            )
                        }
                        TextButton(onClick = {
                            nameDraft = displayName
                            showNameEditor = true
                        }) { Text("Edit") }
                    }
                }
            }

            item {
                GroupedCard {
                    SectionLabel("Appearance")
                    SettingsSwitchRow(
                        title = "Dark theme",
                        subtitle = "On keeps Kineto's midnight navy. Off follows this phone's setting",
                        checked = forceDark,
                        onCheckedChange = { AppPreferences.setForceDark(context, it) }
                    )
                }
            }

            item {
                GroupedCard {
                    SectionLabel("Phone to phone")
                    SettingsSwitchRow(
                        title = "Visible now",
                        subtitle = "Let other Kineto phones find you",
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
                    HorizontalDivider(color = grouped.hairline)
                    SettingsSwitchRow(
                        title = "Always accept",
                        subtitle = "Skip the prompt only for phones you accepted before",
                        checked = autoAccept,
                        onCheckedChange = { nearby.setAutoAccept(context, it) }
                    )
                    HorizontalDivider(color = grouped.hairline)
                    SettingsSwitchRow(
                        title = "Skip identical copies",
                        subtitle = "Do not save a file whose bytes already arrived",
                        checked = skipIdentical,
                        onCheckedChange = { nearby.setSkipIdenticalFiles(context, it) }
                    )
                    HorizontalDivider(color = grouped.hairline)
                    SettingsSwitchRow(
                        title = "Hide when idle",
                        subtitle = "Turn Visible off after 5 minutes without a transfer",
                        checked = autoHide,
                        onCheckedChange = { nearby.setAutoHideVisible(context, it) }
                    )
                    HorizontalDivider(color = grouped.hairline)
                    SettingsSwitchRow(
                        title = "Reduce motion",
                        subtitle = "Short cross-fades instead of full animations",
                        checked = reduceMotion,
                        onCheckedChange = { AppPreferences.setReduceMotion(context, it) }
                    )
                    HorizontalDivider(color = grouped.hairline)
                    SettingsSwitchRow(
                        title = "Animate over other apps",
                        subtitle = "Show the transfer animation on top of the open app",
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

            item {
                GroupedCard {
                    SectionLabel("Received files")
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Save folder", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = if (saveTree == null) {
                                    if (autoOrganize) "Downloads/Kineto/Photos, Videos, …" else "Downloads/Kineto"
                                } else {
                                    "A folder you picked"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = grouped.onPill
                            )
                        }
                        if (saveTree != null) {
                            TextButton(onClick = { nearby.setSaveTree(context, null) }) {
                                Text("Reset")
                            }
                        }
                        TextButton(onClick = { folderLauncher.launch(null) }) {
                            Text("Choose")
                        }
                    }
                    HorizontalDivider(color = grouped.hairline)
                    SettingsSwitchRow(
                        title = "Auto-organize received files",
                        subtitle = "Sort into Photos, Videos, Audio, Documents, Archives, APKs and Other",
                        checked = autoOrganize,
                        onCheckedChange = { AppPreferences.setAutoOrganizeFiles(context, it) }
                    )
                }
            }

            item {
                GroupedCard {
                    val legacyNames = trusted.filterNot { name ->
                        trustedDevices.any { it.name.equals(name, ignoreCase = true) }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                AppPreferences.setTrustedDevicesCollapsed(
                                    context,
                                    !trustedDevicesCollapsed
                                )
                            },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (trustedDevicesCollapsed) "\u25b8" else "\u25be",
                            style = MaterialTheme.typography.titleMedium,
                            color = grouped.onPill,
                            modifier = Modifier.padding(end = 6.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text("Trusted devices", style = MaterialTheme.typography.titleMedium)
                                Surface(
                                    color = grouped.brandSoft,
                                    contentColor = grouped.brand,
                                    shape = CircleShape
                                ) {
                                    Text(
                                        text = (trustedDevices.size + legacyNames.size).toString(),
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.padding(
                                            horizontal = 7.dp,
                                            vertical = 1.dp
                                        )
                                    )
                                }
                            }
                            Text(
                                text = "Phones and PCs you allowed",
                                style = MaterialTheme.typography.bodySmall,
                                color = grouped.onPill
                            )
                        }
                    }
                    AnimatedVisibility(visible = !trustedDevicesCollapsed) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (trustedDevices.isEmpty() && legacyNames.isEmpty()) {
                                Text(
                                    text = "None yet. A new phone or PC shows a one-tap prompt the first time.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = grouped.onPill
                                )
                            }
                            trustedDevices.forEachIndexed { index, device ->
                                if (index > 0) HorizontalDivider(color = grouped.hairline)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = device.name,
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = if (device.kind == AppPreferences.DEVICE_KIND_PC) {
                                                "PC browser · always allowed"
                                            } else {
                                                "Phone · always allowed"
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = grouped.onPill
                                        )
                                    }
                                    TextButton(onClick = {
                                        AppPreferences.removeTrustedDevice(context, device.id)
                                    }) { Text("Remove") }
                                }
                            }
                            legacyNames.forEachIndexed { index, name ->
                                if (trustedDevices.isNotEmpty() || index > 0) {
                                    HorizontalDivider(color = grouped.hairline)
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = name,
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "Phone · remembered",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = grouped.onPill
                                        )
                                    }
                                    TextButton(onClick = {
                                        AppPreferences.removeTrustedPeer(context, name)
                                    }) { Text("Remove") }
                                }
                            }
                        }
                    }
                }
            }

            item {
                GroupedCard {
                    SectionLabel("Privacy")
                    SettingsSwitchRow(
                        title = "Incognito mode",
                        subtitle = "Transfer as usual without saving recent history, scratchpad, or thumbnails",
                        checked = incognito,
                        onCheckedChange = { AppPreferences.setIncognitoMode(context, it) }
                    )
                }
            }

            item {
                GroupedCard {
                    SectionLabel("PC browser")
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (running) "Server running" else "Server stopped",
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = serverUrl ?: "No network address yet",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = grouped.onPill,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        TextButton(onClick = {
                            if (running) queue.stopServer(context) else queue.startServer(context)
                        }) { Text(if (running) "Stop" else "Start") }
                    }

                    HorizontalDivider(color = grouped.hairline)

                    Text(
                        text = "The server starts by itself when a PC is connected over USB " +
                            "or USB tethering, and stops when that link goes away. Use Start " +
                            "and Stop above, or the Kineto server tile, at any other time.",
                        style = MaterialTheme.typography.bodySmall,
                        color = grouped.onPill
                    )

                    SettingsSwitchRow(
                        title = "Keep files after download",
                        subtitle = "Files stay in the list so the PC can fetch them again",
                        checked = keepAfterDownload,
                        onCheckedChange = { queue.setKeepAfterDownload(context, it) }
                    )

                    SettingsSwitchRow(
                        title = "Use HTTPS for the PC link",
                        subtitle = "Encrypts the local link. The browser still warns until you trust this phone's certificate.",
                        checked = useHttps,
                        onCheckedChange = { queue.setUseHttps(context, it) }
                    )

                    SettingsSwitchRow(
                        title = "Clipboard handoff",
                        subtitle = "Pick up text you copy when Kineto opens. The PC sees it on the link page.",
                        checked = clipboardHandoff,
                        onCheckedChange = { AppPreferences.setClipboardHandoff(context, it) }
                    )

                    HorizontalDivider(color = grouped.hairline)

                    Text(
                        text = if (useHttps) {
                            "On the PC: open the HTTPS link, save /kineto.crt, then install it " +
                                "for Local Machine in Trusted Root Certification Authorities. " +
                                "Chrome then stops warning and stops blocking downloads."
                        } else {
                            "A cable alone is not a network. Turn on USB tethering, or run " +
                                "adb reverse tcp:8080 tcp:8080 on the PC, then open the link."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = grouped.onPill
                    )

                    if (useHttps && certFingerprint.isNotBlank()) {
                        Text(
                            text = "Certificate fingerprint (SHA-256)",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = certFingerprint,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = grouped.onPill
                        )
                        TextButton(
                            onClick = { copy(certFingerprint, "Fingerprint") },
                            contentPadding = PaddingValues(0.dp)
                        ) { Text("Copy fingerprint") }
                    }
                    TextButton(
                        onClick = {
                            NetworkMonitor(context.applicationContext).openTetheringSettings()
                        },
                        contentPadding = PaddingValues(0.dp)
                    ) { Text("Open USB tethering settings") }
                }
            }

            item {
                GroupedCard {
                    SectionLabel("Readiness")
                    val diagnostics = remember(tick) { diagnosticsFor(context) }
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
                        detail = if (diagnostics.bluetoothOk) "On" else "Off — needed to find phones",
                        ok = diagnostics.bluetoothOk,
                        actionLabel = if (diagnostics.bluetoothOk) null else "Turn on",
                        onAction = if (diagnostics.bluetoothOk) null else ({ withBluetooth { } })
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
                        detail = if (diagnostics.wifiOk) "On" else "Off — Wi-Fi carries the files",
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

            if (QuickSettingsTiles.isAddSupported()) {
                item {
                    GroupedSurface(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "Quick Settings tiles",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Text(
                                    text = "Add both tiles: Receiving for phones, Server for PC",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = grouped.onPill
                                )
                            }
                            TextButton(onClick = { QuickSettingsTiles.requestAddBoth(context) }) {
                                Text("Add")
                            }
                        }
                    }
                }
            }

            item {
                GroupedSurface(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        SectionLabel("About")
                        Text(
                            text = "Received files land in Downloads/Kineto.",
                            style = MaterialTheme.typography.bodySmall,
                            color = grouped.onPill
                        )
                        Text(
                            text = "Version " + versionName(context),
                            style = MaterialTheme.typography.bodySmall,
                            color = grouped.onPill
                        )
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(4.dp)) }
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
                TextButton(onClick = {
                    nearby.renameSelf(context, nameDraft)
                    showNameEditor = false
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showNameEditor = false }) { Text("Cancel") }
            }
        )
    }

}

@Composable
private fun SettingsSwitchRow(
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

private fun versionName(context: Context): String = runCatching {
    context.packageManager.getPackageInfo(context.packageName, 0).versionName
}.getOrNull() ?: "1.1"
