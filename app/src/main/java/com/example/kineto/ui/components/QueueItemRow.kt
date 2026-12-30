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
import com.example.kineto.ui.typeBadge

@Composable
internal fun ActiveTransfersCard(
    items: List<UnifiedTransfer>,
    onRetry: (String) -> Unit,
    onCancel: (String) -> Unit = {}
) {
    val grouped = LocalGroupedColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
    ) {
        GroupedSurface(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "ACTIVE TRANSFERS",
                    style = MaterialTheme.typography.labelSmall,
                    color = grouped.onPill
                )
                items.take(3).forEachIndexed { index, row ->
                    if (index > 0) Hairline()
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = row.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val stats = when (row.status) {
                                    UnifiedTransfer.Status.DONE -> "Done \u00b7 ${row.direction}"
                                    UnifiedTransfer.Status.FAILED -> row.direction + " \u00b7 " +
                                        (row.error ?: "Failed")
                                    UnifiedTransfer.Status.ACTIVE -> buildString {
                                        append(row.direction)
                                        append(" \u00b7 ${row.percent}%")
                                        append(" \u00b7 ${TransferFormat.bytes(row.bytes)} / ")
                                        append(TransferFormat.bytes(row.total, "unknown size"))
                                        if (row.speedBps > 0L) {
                                            append(" \u00b7 ${TransferFormat.perSecond(row.speedBps)}")
                                        }
                                        if (row.etaSeconds > 0L) {
                                            append(" \u00b7 ETA ${TransferFormat.eta(row.etaSeconds)}")
                                        }
                                    }
                                }
                                Text(
                                    text = stats,
                                    style = MaterialTheme.typography.labelSmall.withTabularNumbers(),
                                    fontFamily = FontFamily.Monospace,
                                    color = grouped.onPill,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (row.status == UnifiedTransfer.Status.ACTIVE) {
                                TonalPill(
                                    text = "Cancel",
                                    onClick = { onCancel(row.key) },
                                    modifier = Modifier.semantics {
                                        contentDescription = "Cancel ${row.name}"
                                    }
                                )
                            }
                            if (row.status == UnifiedTransfer.Status.FAILED && row.canRetry) {
                                TonalPill(
                                    text = "Retry",
                                    onClick = { onRetry(row.key) },
                                    modifier = Modifier.semantics {
                                        contentDescription = "Retry ${row.name}"
                                    }
                                )
                            }
                        }
                        if (row.status == UnifiedTransfer.Status.ACTIVE) {
                            val progress = if (row.total > 0L) {
                                (row.bytes.toFloat() / row.total).coerceIn(0f, 1f)
                            } else {
                                0f
                            }
                            if (row.total > 0L) {
                                LinearProgressIndicator(
                                    progress = { progress },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(3.dp),
                                    color = grouped.brand,
                                    trackColor = grouped.hairline
                                )
                            } else {
                                LinearProgressIndicator(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(3.dp),
                                    color = grouped.brand,
                                    trackColor = grouped.hairline
                                )
                            }
                        }
                    }
                }
                if (items.size > 3) {
                    Text(
                        text = "+${items.size - 3} more",
                        style = MaterialTheme.typography.labelSmall,
                        color = grouped.onPill
                    )
                }
            }
        }
    }
}

@Composable
internal fun QueuedItemRow(
    item: QueuedItem,
    sentBadge: String? = null,
    onRemove: () -> Unit,
    onPreview: () -> Unit,
    selecting: Boolean = false,
    checked: Boolean = false,
    onToggleSelect: () -> Unit = {},
    modifier: Modifier = Modifier,
    onMoveToTop: () -> Unit = {},
    onPause: () -> Unit = {},
    onStop: () -> Unit = {},
    onResume: () -> Unit = {},
    onRetry: () -> Unit = {},
    onOpenFile: () -> Unit = {},
    onOpenFolder: () -> Unit = {},
    onShareAgain: () -> Unit = {}
) {
    val grouped = LocalGroupedColors.current
    val kind = fileKindFor(item.mimeType, item.fileName)
    val pending = QueuedItem.isPending(item.status)
    val active = QueuedItem.isActive(item.status)
    val completed = QueuedItem.isCompleted(item.status)
    val failed = item.status == QueuedItem.STATUS_FAILED

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (selecting) {
                        Modifier
                            .semantics {
                                role = Role.Checkbox
                                stateDescription = if (checked) "Selected" else "Not selected"
                            }
                            .clickable(onClick = onToggleSelect)
                    } else {
                        Modifier
                    }
                )
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (selecting) {
                Checkbox(
                    checked = checked,
                    onCheckedChange = { onToggleSelect() },
                    modifier = Modifier.semantics {
                        contentDescription = "Select ${item.fileName}"
                        stateDescription = if (checked) "Selected" else "Not selected"
                    }
                )
            }
            FileThumbSurface(
                uri = item.contentUri,
                mimeType = item.mimeType,
                fileName = item.fileName,
                corner = 10.dp,
                modifier = Modifier.size(44.dp),
                onClick = onPreview
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.fileName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = typeBadge(kind),
                        style = MaterialTheme.typography.labelSmall,
                        color = grouped.onPill
                    )
                    Text(
                        text = "\u00b7",
                        style = MaterialTheme.typography.bodySmall,
                        color = grouped.onPill
                    )
                    Text(
                        text = if (active && item.bytesTransferred > 0L && item.sizeBytes > 0L) {
                            val pct = ((item.bytesTransferred.coerceAtMost(item.sizeBytes) * 100L) /
                                item.sizeBytes).toInt()
                            "$pct% \u00b7 ${TransferFormat.bytes(item.bytesTransferred)} / ${TransferFormat.bytes(item.sizeBytes)}"
                        } else {
                            TransferFormat.bytes(item.sizeBytes, "unknown size")
                        },
                        style = MaterialTheme.typography.bodySmall.withTabularNumbers(),
                        fontFamily = FontFamily.Monospace,
                        color = grouped.onPill,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (sentBadge != null) {
                        Text(
                            text = "\u00b7",
                            style = MaterialTheme.typography.bodySmall,
                            color = grouped.onPill
                        )
                        Text(
                            text = sentBadge,
                            style = MaterialTheme.typography.labelSmall,
                            color = grouped.ink,
                            maxLines = 1
                        )
                    }
                }
            }
            StatusChip(status = item.status)
            val removeInteraction = remember { MutableInteractionSource() }
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(grouped.cardSoft)
                    .pressBounce(removeInteraction, pressedScale = 0.85f)
                    .semantics { contentDescription = "Remove ${item.fileName}" }
                    .clickable(
                        interactionSource = removeInteraction,
                        indication = null,
                        onClick = onRemove
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "\u00d7",
                    fontSize = 17.sp,
                    lineHeight = 17.sp,
                    color = grouped.onPill
                )
            }
        }

        if (active) {
            val progress by animateFloatAsState(
                targetValue = if (item.sizeBytes > 0L) {
                    (item.bytesTransferred.toFloat() / item.sizeBytes).coerceIn(0f, 1f)
                } else {
                    0f
                },
                animationSpec = tween(durationMillis = 220, easing = LinearEasing),
                label = "queue-row-progress"
            )
            val barModifier = Modifier
                .fillMaxWidth()
                .padding(start = 70.dp, end = 16.dp, bottom = 8.dp)
                .height(3.dp)
                .clip(RoundedCornerShape(50))
            if (item.sizeBytes > 0L) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = barModifier,
                    color = grouped.brand,
                    trackColor = grouped.hairline
                )
            } else {
                LinearProgressIndicator(
                    modifier = barModifier,
                    color = grouped.brand,
                    trackColor = grouped.hairline
                )
            }
        }

        if (!selecting) {
            when {
                pending -> Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 70.dp, end = 12.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    RowAction(
                        text = "\u2191 Top",
                        onClick = onMoveToTop,
                        modifier = Modifier.semantics {
                            contentDescription = "Move ${item.fileName} to top"
                        }
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    if (kind == FileKind.VIDEO) {
                        RowAction(text = "Preview", onClick = onPreview)
                    }
                    RowAction(
                        text = if (item.status == QueuedItem.STATUS_PAUSED) "Resume" else "Pause",
                        onClick = if (item.status == QueuedItem.STATUS_PAUSED) onResume else onPause,
                        modifier = Modifier.semantics {
                            contentDescription = if (item.status == QueuedItem.STATUS_PAUSED) {
                                "Resume ${item.fileName}"
                            } else {
                                "Pause ${item.fileName}"
                            }
                        }
                    )
                }
                active -> Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 70.dp, end = 12.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val percent = if (item.sizeBytes > 0L) {
                        ((item.bytesTransferred.coerceAtMost(item.sizeBytes) * 100L) /
                            item.sizeBytes).toInt()
                    } else {
                        0
                    }
                    val stats = buildString {
                        append("$percent% \u00b7 ")
                        append(TransferFormat.bytes(item.bytesTransferred))
                        append(" / ")
                        append(TransferFormat.bytes(item.sizeBytes, "unknown size"))
                        if (item.speedBps > 0L) {
                            append(" \u00b7 ")
                            append(TransferFormat.perSecond(item.speedBps))
                        }
                        if (item.etaSeconds > 0L) {
                            append(" \u00b7 ETA ")
                            append(TransferFormat.eta(item.etaSeconds))
                        } else if (item.sizeBytes > 0L && item.bytesTransferred < item.sizeBytes) {
                            append(" \u00b7 ETA Calculating...")
                        }
                    }
                    Text(
                        text = stats,
                        style = MaterialTheme.typography.labelSmall.withTabularNumbers(),
                        fontFamily = FontFamily.Monospace,
                        color = grouped.onPill,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (kind == FileKind.VIDEO) {
                        RowAction(text = "Preview", onClick = onPreview)
                    }
                    RowAction(
                        text = "Stop",
                        onClick = onStop,
                        modifier = Modifier.semantics { contentDescription = "Stop ${item.fileName}" }
                    )
                }
                failed -> Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 70.dp, end = 12.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = item.error ?: "Transfer failed",
                        style = MaterialTheme.typography.bodySmall,
                        color = grouped.onPill,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (kind == FileKind.VIDEO) {
                        RowAction(text = "Preview", onClick = onPreview)
                    }
                    TonalPill(
                        text = "Retry",
                        onClick = onRetry,
                        modifier = Modifier.semantics { contentDescription = "Retry ${item.fileName}" }
                    )
                }
                completed -> Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 64.dp, end = 8.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (kind == FileKind.VIDEO) {
                        RowAction(text = "Preview", onClick = onPreview)
                    }
                    RowAction(
                        text = "Open file",
                        onClick = onOpenFile,
                        modifier = Modifier.semantics { contentDescription = "Open ${item.fileName}" }
                    )
                    RowAction(
                        text = "Open folder",
                        onClick = onOpenFolder,
                        modifier = Modifier.semantics { contentDescription = "Open folder for ${item.fileName}" }
                    )
                    RowAction(
                        text = "Share again",
                        onClick = onShareAgain,
                        modifier = Modifier.semantics { contentDescription = "Share ${item.fileName} again" }
                    )
                }
            }
        }
    }
}

@Composable
internal fun StatusChip(status: String) {
    val grouped = LocalGroupedColors.current
    val label = when (status) {
        QueuedItem.STATUS_COMPLETED -> "Done"
        QueuedItem.STATUS_SENT -> "Sent"
        QueuedItem.STATUS_SENDING -> "Sending"
        QueuedItem.STATUS_PAUSED -> "Paused"
        QueuedItem.STATUS_FAILED -> "Failed"
        QueuedItem.STATUS_DOWNLOADING -> "Sending"
        QueuedItem.STATUS_RECEIVING -> "Receiving"
        QueuedItem.STATUS_RECEIVED -> "Received"
        else -> "Queued"
    }
    val done = QueuedItem.isCompleted(status)
    val active = QueuedItem.isActive(status) || status == QueuedItem.STATUS_PAUSED
    val failed = status == QueuedItem.STATUS_FAILED
    val color = when {
        done -> grouped.success
        failed -> grouped.danger
        active -> grouped.warning
        else -> grouped.onPill
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .background(color, CircleShape)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = color
        )
    }
}

/** Minimal eye glyph: open eye for Incognito off, slashed eye for Incognito on. */
@Composable
internal fun IncognitoEyeGlyph(
    slashed: Boolean,
    tint: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = 1.7.dp.toPx()
        val eye = Path().apply {
            moveTo(w * 0.08f, h * 0.50f)
            cubicTo(w * 0.26f, h * 0.20f, w * 0.74f, h * 0.20f, w * 0.92f, h * 0.50f)
            cubicTo(w * 0.74f, h * 0.80f, w * 0.26f, h * 0.80f, w * 0.08f, h * 0.50f)
            close()
        }
        drawPath(
            path = eye,
            color = tint,
            style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
        drawCircle(
            color = tint,
            radius = h * 0.14f,
            center = Offset(w * 0.50f, h * 0.50f)
        )
        if (slashed) {
            drawLine(
                color = tint,
                start = Offset(w * 0.15f, h * 0.86f),
                end = Offset(w * 0.85f, h * 0.14f),
                strokeWidth = stroke,
                cap = StrokeCap.Round
            )
        }
    }
}
