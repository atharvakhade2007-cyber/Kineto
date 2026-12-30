package com.example.kineto.ui.components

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
import com.example.kineto.ui.MODE_PC
import com.example.kineto.ui.MODE_PHONE

@Composable
internal fun MainHeader(
    incognito: Boolean,
    onToggleIncognito: () -> Unit,
    onRefresh: () -> Unit,
    refreshing: Boolean,
    onOpenSettings: () -> Unit,
    onOpenHistory: () -> Unit
) {
    val grouped = LocalGroupedColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Kineto",
                style = MaterialTheme.typography.displayLarge
            )
            Text(
                text = AppVersion.label,
                style = MaterialTheme.typography.labelMedium,
                fontFamily = FontFamily.Monospace,
                color = grouped.onPill
            )
        }
        // Icon-only Incognito toggle: open eye when off, slashed eye on a soft
        // charcoal disc when on. Colour is animated on the GPU and taps are debounced.
        val eyeInteraction = remember { MutableInteractionSource() }
        var lastEyeToggleAt by remember { mutableStateOf(0L) }
        val eyeBackground by animateColorAsState(
            targetValue = if (incognito) grouped.cardSoft else Color.Transparent,
            animationSpec = tween(durationMillis = 180),
            label = "incognito-eye-bg"
        )
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(eyeBackground)
                .pressBounce(eyeInteraction, pressedScale = 0.86f)
                .clickable(
                    interactionSource = eyeInteraction,
                    indication = null,
                    onClick = {
                        val now = System.currentTimeMillis()
                        if (now - lastEyeToggleAt >= 350L) {
                            lastEyeToggleAt = now
                            onToggleIncognito()
                        }
                    }
                )
                .semantics {
                    contentDescription = if (incognito) {
                        "Incognito mode on"
                    } else {
                        "Incognito mode off"
                    }
                    stateDescription = if (incognito) "On" else "Off"
                    role = Role.Switch
                },
            contentAlignment = Alignment.Center
        ) {
            IncognitoEyeGlyph(
                slashed = incognito,
                tint = if (incognito) grouped.brand else grouped.onPill,
                modifier = Modifier.size(20.dp)
            )
        }
        Spacer(modifier = Modifier.width(4.dp))
        CircleIconButton(
            onClick = onOpenHistory,
            modifier = Modifier
                .size(44.dp)
                .semantics { contentDescription = "History" }
        ) {
            HistoryClockGlyph(tint = grouped.onPill, modifier = Modifier.size(20.dp))
        }
        Spacer(modifier = Modifier.width(4.dp))
        CircleIconButton(
            onClick = { if (!refreshing) onRefresh() },
            modifier = Modifier
                .size(44.dp)
                .semantics {
                    contentDescription = "Refresh everything"
                    stateDescription = if (refreshing) "Refreshing" else "Idle"
                }
        ) {
            if (refreshing) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    color = grouped.onPill,
                    strokeWidth = 2.dp
                )
            } else {
                RefreshGlyph(tint = grouped.onPill, modifier = Modifier.size(20.dp))
            }
        }
        Spacer(modifier = Modifier.width(4.dp))
        CircleIconButton(
            onClick = onOpenSettings,
            modifier = Modifier
                .size(44.dp)
                .semantics { contentDescription = "Settings" }
        ) {
            GearIcon(color = grouped.onPill)
        }
    }
}

/** Dual-arrow sync loop with a small central network pulse dot. */
@Composable
internal fun RefreshGlyph(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val stroke = 1.8.dp.toPx()
        val radius = size.minDimension * 0.36f
        val center = Offset(size.width / 2f, size.height / 2f)
        fun drawSyncArc(startAngle: Float, sweepAngle: Float) {
            drawArc(
                color = tint,
                startAngle = startAngle,
                sweepAngle = sweepAngle,
                useCenter = false,
                topLeft = Offset(center.x - radius, center.y - radius),
                size = Size(radius * 2f, radius * 2f),
                style = Stroke(width = stroke, cap = StrokeCap.Round)
            )
            val end = Math.toRadians((startAngle + sweepAngle).toDouble())
            val tip = Offset(
                center.x + radius * kotlin.math.cos(end).toFloat(),
                center.y + radius * kotlin.math.sin(end).toFloat()
            )
            val tangent = end + Math.PI / 2.0
            val head = radius * 0.46f
            val spread = Math.toRadians(38.0)
            val armA = Offset(
                tip.x - head * kotlin.math.cos(tangent - spread).toFloat(),
                tip.y - head * kotlin.math.sin(tangent - spread).toFloat()
            )
            val armB = Offset(
                tip.x - head * kotlin.math.cos(tangent + spread).toFloat(),
                tip.y - head * kotlin.math.sin(tangent + spread).toFloat()
            )
            drawLine(tint, armA, tip, stroke, cap = StrokeCap.Round)
            drawLine(tint, armB, tip, stroke, cap = StrokeCap.Round)
        }
        drawSyncArc(startAngle = 200f, sweepAngle = 140f)
        drawSyncArc(startAngle = 20f, sweepAngle = 140f)
        drawCircle(color = tint, radius = size.minDimension * 0.085f, center = center)
    }
}

/** Minimal clock glyph for the History button. */
@Composable
internal fun HistoryClockGlyph(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val stroke = 1.7.dp.toPx()
        val r = size.minDimension * 0.42f
        drawCircle(color = tint, radius = r, style = Stroke(stroke))
        drawLine(
            color = tint,
            start = Offset(center.x, center.y),
            end = Offset(center.x, center.y - r * 0.55f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = tint,
            start = Offset(center.x, center.y),
            end = Offset(center.x + r * 0.42f, center.y + r * 0.2f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

/** Docked floating pill switch: PC browser | Phone to phone. */
@Composable
internal fun DockedModeSwitcher(
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val grouped = LocalGroupedColors.current
    val labels = listOf("Browser", "Nearby Phones")
    val trackShape = RoundedCornerShape(50)
    val squish = remember { Animatable(0f) }
    var firstRun by remember { mutableStateOf(true) }
    LaunchedEffect(selected) {
        if (firstRun) {
            firstRun = false
            return@LaunchedEffect
        }
        // Quick stretch on travel, then settle back with spring overshoot.
        squish.snapTo(0f)
        squish.animateTo(1f, animationSpec = tween(130))
        squish.animateTo(0f, animationSpec = AppMotion.bouncy)
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .height(54.dp)
            .clip(trackShape)
            .background(grouped.cardSoft)
            .border(0.5.dp, grouped.hairline, trackShape)
            .padding(4.dp)
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val half = maxWidth / 2f
            val thumbOffset by animateDpAsState(
                targetValue = if (selected == MODE_PHONE) half else 0.dp,
                animationSpec = AppMotion.bouncyDp,
                label = "segment-thumb"
            )
            val stretch = squish.value
            Box(
                modifier = Modifier
                    .offset(x = thumbOffset)
                    .width(half)
                    .fillMaxHeight()
                    .graphicsLayer {
                        scaleX = 1f + 0.12f * stretch
                        scaleY = 1f - 0.06f * stretch
                    }
                    .clip(trackShape)
                    .background(grouped.card)
            )
            Row(modifier = Modifier.fillMaxSize()) {
                labels.forEachIndexed { index, label ->
                    val active = index == selected
                    val labelColor by animateColorAsState(
                        targetValue = if (active) grouped.brand else grouped.onPill,
                        animationSpec = AppMotion.bouncyColor,
                        label = "segment-label"
                    )
                    val interaction = remember { MutableInteractionSource() }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(trackShape)
                            .pressBounce(interaction, pressedScale = 0.94f)
                            .clickable(
                                interactionSource = interaction,
                                indication = null
                            ) { onSelect(index) },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                            color = labelColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

/**
 * Header server block. Three faces: stopped, live and USB-cable hint.
 *
 * Action order is fixed: Stop is the high-contrast solid white pill, while Share link is
 * the secondary outlined pill in the top-right slot. The URL field and the PIN badge copy
 * on tap.
 */
@Composable
internal fun StatusHeroCard(
    running: Boolean,
    status: NetworkMonitor.ConnectionStatus,
    usbConnected: Boolean,
    serverUrl: String?,
    pin: String = "",
    fingerprint: String = "",
    httpsOn: Boolean = true,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onShareLink: () -> Unit,
    onCopyUrl: () -> Unit,
    onCopyPin: () -> Unit,
    onOpenTethering: () -> Unit
) {
    val grouped = LocalGroupedColors.current
    val interfaceLabel = when {
        status.isUsbTethering -> "USB Tethering"
        status.isConnected -> "Wi-Fi LAN"
        else -> "No network"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    ServerHeartbeat(running = running)
                    Text(
                        text = "PC SERVER",
                        style = MaterialTheme.typography.labelSmall,
                        color = grouped.onPill
                    )
                }
                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = when {
                            !running -> "Off"
                            serverUrl != null -> "On"
                            else -> "Waiting"
                        },
                        style = MaterialTheme.typography.displayMedium
                    )
                    if (running) {
                        Text(
                            text = ":" + (serverUrl?.substringAfterLast(':', "")
                                ?.takeIf { it.isNotBlank() }
                                ?: if (httpsOn) "8443" else "8080"),
                            style = MaterialTheme.typography.labelMedium,
                            fontFamily = FontFamily.Monospace,
                            color = grouped.onPill,
                            modifier = Modifier.padding(bottom = 6.dp)
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .background(
                                if (status.isConnected) grouped.success else grouped.onPill,
                                CircleShape
                            )
                    )
                    Text(
                        text = interfaceLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (running) grouped.success else grouped.onPill
                    )
                    status.ipAddress?.let { ip ->
                        Text(
                            text = "\u00b7 $ip",
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = grouped.onPill,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            // Secondary outlined action sits in the top-right slot; Stop is the white pill.
            if (running && serverUrl != null) {
                ShareLinkPill(onClick = onShareLink)
            }
        }

        if (!running) {
            // State A: stopped, one clear white pill.
            Text(
                text = "Open Kineto on your PC. This phone serves the page on your network.",
                style = MaterialTheme.typography.bodySmall,
                color = grouped.onPill
            )
            PillButton(
                text = "Start server",
                onClick = onStart,
                modifier = Modifier.fillMaxWidth()
            )
        } else if (serverUrl != null) {
            // State B: the whole URL field copies on tap, with a compact PIN badge
            // beside the usual read-only details.
            val urlInteraction = remember { MutableInteractionSource() }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.medium)
                    .background(grouped.cardSoft)
                    .pressBounce(urlInteraction, pressedScale = 0.98f)
                    .clickable(
                        interactionSource = urlInteraction,
                        indication = null,
                        onClick = onCopyUrl
                    )
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = serverUrl,
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "Tap to copy",
                    style = MaterialTheme.typography.labelSmall,
                    color = grouped.onPill
                )
            }
            if (pin.isNotBlank()) {
                val pinInteraction = remember { MutableInteractionSource() }
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(grouped.cardSoft)
                        .border(1.dp, grouped.hairline, CircleShape)
                        .pressBounce(pinInteraction, pressedScale = 0.95f)
                        .clickable(
                            interactionSource = pinInteraction,
                            indication = null,
                            onClick = onCopyPin
                        )
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "PIN",
                        style = MaterialTheme.typography.labelSmall,
                        color = grouped.onPill
                    )
                    Text(
                        text = pin,
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = FontFamily.Monospace,
                        color = grouped.ink
                    )
                    Text(
                        text = "Copy",
                        style = MaterialTheme.typography.labelSmall,
                        color = grouped.onPill
                    )
                }
            }
            if (httpsOn && fingerprint.isNotBlank()) {
                Text(
                    text = "SHA-256  $fingerprint",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = grouped.onPill,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }
            Hairline()
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Server runs until you stop it.",
                    style = MaterialTheme.typography.bodySmall,
                    color = grouped.onPill,
                    modifier = Modifier.weight(1f)
                )
                // High-contrast Stop pill, matching the old white Share button.
                StopServerPill(onClick = onStop)
            }
        } else {
            Text(
                text = "Connect to Wi-Fi or USB tethering to get the link.",
                style = MaterialTheme.typography.bodySmall,
                color = grouped.onPill
            )
        }

        // State C: a cable is in but the PC still has no route to this phone.
        if (usbConnected && !status.isUsbTethering) {
            Hairline()
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "USB cable connected",
                    style = MaterialTheme.typography.titleSmall
                )
                Text(
                    text = "Your PC cannot reach this phone over the cable until USB " +
                        "tethering is on.",
                    style = MaterialTheme.typography.bodySmall,
                    color = grouped.onPill
                )
                TonalPill(
                    text = "Enable USB tethering",
                    onClick = onOpenTethering,
                    compact = false
                )
            }
        }
    }
}

/** Secondary outlined control for sharing the link; Stop owns the high-contrast style. */
@Composable
internal fun ShareLinkPill(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val grouped = LocalGroupedColors.current
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(grouped.cardSoft)
            .border(1.dp, grouped.hairline, CircleShape)
            .pressBounce(interaction, pressedScale = 0.97f)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "Share link",
            style = MaterialTheme.typography.labelLarge,
            color = grouped.ink
        )
    }
}

/** High-contrast solid white Stop control, matching the old primary Share pill. */
@Composable
internal fun StopServerPill(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val grouped = LocalGroupedColors.current
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(grouped.brand)
            .pressBounce(interaction, pressedScale = 0.97f)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .background(grouped.onBrand, RoundedCornerShape(2.dp))
        )
        Text(
            text = "Stop",
            style = MaterialTheme.typography.labelLarge,
            color = grouped.onBrand
        )
    }
}

/** A quiet heartbeat: the pulse animation runs only while the server is up. */
@Composable
internal fun ServerHeartbeat(running: Boolean) {
    val idleColor = LocalGroupedColors.current.onPill
    val liveColor = LocalGroupedColors.current.success
    if (!running) {
        Canvas(Modifier.size(18.dp)) {
            drawCircle(
                color = idleColor,
                radius = size.minDimension * 0.16f,
                center = Offset(size.width / 2f, size.height / 2f)
            )
        }
        return
    }
    val phase by rememberInfiniteTransition(label = "heartbeat").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1800, easing = LinearEasing)),
        label = "heartbeat-phase"
    )
    Canvas(Modifier.size(18.dp)) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val dot = size.minDimension * 0.16f
        drawCircle(
            color = liveColor.copy(alpha = (1f - phase) * 0.45f),
            radius = dot + size.minDimension * 0.28f * phase,
            center = center,
            style = Stroke(width = 1.4.dp.toPx())
        )
        drawCircle(color = liveColor, radius = dot, center = center)
    }
}