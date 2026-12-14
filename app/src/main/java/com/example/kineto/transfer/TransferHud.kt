package com.example.kineto.transfer

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.kineto.prefs.AppPreferences
import com.example.kineto.ui.components.FileTypeMark
import com.example.kineto.ui.components.TransferArrow
import com.example.kineto.ui.theme.LocalTransferGlowColors
import com.example.kineto.ui.theme.TransferStatsLargeTextStyle
import kotlinx.coroutines.delay

private val HudShape = RoundedCornerShape(14.dp)

/**
 * The full-screen card shown for the first moment of a transfer: a paper-like card with the
 * file glyph, the name, the role line and the tick rail along the bottom.
 *
 * No breathing, no glow and no ring: the card is a flat surface with a thin border and a
 * small shadow, so the movement of the sheet above it stays the only motion.
 */
@Composable
fun TransferHud(
    session: TransferSession,
    progress: Float,
    accent: Color,
    modifier: Modifier = Modifier
) {
    val glow = LocalTransferGlowColors.current
    val reduceMotion by AppPreferences.reduceMotion.collectAsState()

    val completed = session.phase == TransferSession.Phase.COMPLETED
    val failed = session.phase == TransferSession.Phase.FAILED
    val badgeScale by animateFloatAsState(
        targetValue = if (completed || failed) 1f else 0f,
        animationSpec = AirDropStyle.pop,
        label = "badge"
    )
    // The finished card settles a few dp lower, as if it were set down on a table.
    val setDown by animateFloatAsState(
        targetValue = if (completed || failed) 1f else 0f,
        animationSpec = AirDropStyle.settle,
        label = "set-down"
    )

    // Live speed: sample the byte counter twice a second and smooth the number.
    val latest = rememberUpdatedState(session)
    var speed by remember(session.id) { mutableStateOf(0f) }
    LaunchedEffect(session.id) {
        var lastBytes = latest.value.bytes
        var lastNanos = 0L
        while (true) {
            delay(500)
            val now = System.nanoTime()
            val current = latest.value
            if (current.phase != TransferSession.Phase.FLOWING) {
                speed = 0f
            } else if (lastNanos != 0L) {
                val seconds = (now - lastNanos) / 1_000_000_000.0
                val delta = current.bytes - lastBytes
                if (seconds > 0.15 && delta > 0L) {
                    val instant = delta / seconds / 1_000_000.0
                    speed = if (speed <= 0f) instant.toFloat() else speed * 0.6f + instant.toFloat() * 0.4f
                }
            }
            lastBytes = current.bytes
            lastNanos = now
        }
    }

    Column(
        modifier = modifier
            .graphicsLayer {
                translationY = if (reduceMotion) 0f else setDown * 4.dp.toPx()
            }
            .shadow(elevation = 10.dp, shape = HudShape)
            .clip(HudShape)
            .background(glow.capsuleScrim)
            .border(1.dp, accent.copy(alpha = 0.35f), HudShape)
            .widthIn(max = 320.dp)
            .padding(horizontal = 14.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(modifier = Modifier.size(46.dp), contentAlignment = Alignment.Center) {
                GlyphTileFill(
                    fileName = session.fileName,
                    accent = accent,
                    progress = progress,
                    outgoing = session.outgoing,
                    modifier = Modifier.size(46.dp)
                )

                if (completed || failed) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .size(20.dp)
                            .graphicsLayer {
                                scaleX = badgeScale
                                scaleY = badgeScale
                            }
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (failed) MaterialTheme.colorScheme.error else glow.success),
                        contentAlignment = Alignment.Center
                    ) {
                        Canvas(Modifier.size(10.dp)) {
                            val path = Path().apply {
                                if (failed) {
                                    moveTo(0f, 0f)
                                    lineTo(size.width, size.height)
                                    moveTo(size.width, 0f)
                                    lineTo(0f, size.height)
                                } else {
                                    moveTo(size.width * 0.06f, size.height * 0.55f)
                                    lineTo(size.width * 0.38f, size.height * 0.88f)
                                    lineTo(size.width * 0.96f, size.height * 0.16f)
                                }
                            }
                            drawPath(
                                path = path,
                                color = Color.White,
                                style = Stroke(width = 1.7.dp.toPx(), cap = StrokeCap.Round)
                            )
                        }
                    }
                }
            }

            Column(
                modifier = Modifier.widthIn(min = 150.dp, max = 210.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = session.fileName,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                StatusLine(session = session, accent = accent)
                if (session.total > 0L) {
                    Text(
                        text = "${humanSize(session.bytes)} of ${humanSize(session.total)}" +
                            speedSuffix(speed, session),
                        style = TransferStatsLargeTextStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                } else if (session.phase == TransferSession.Phase.HANDSHAKING) {
                    Text(
                        text = "Keep the phones close",
                        style = TransferStatsLargeTextStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }
        }

        DataRail(
            progress = progress,
            outgoing = session.outgoing,
            accent = accent,
            completed = session.isTerminal,
            reduceMotion = reduceMotion,
            modifier = Modifier
                .fillMaxWidth()
                .height(14.dp)
        )
    }
}

/** The role mark plus the phase text. */
@Composable
private fun StatusLine(session: TransferSession, accent: Color) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        TransferArrow(outgoing = session.outgoing, color = accent)
        Text(
            text = statusText(session),
            style = TransferStatsLargeTextStyle,
            color = accent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * The live speed and the time left, kept on the byte line so a long phone name never
 * clips them. The estimate uses the smoothed speed the card already shows.
 */
private fun speedSuffix(speed: Float, session: TransferSession): String {
    if (speed <= 0.05f || session.phase != TransferSession.Phase.FLOWING) return ""
    val rate = if (speed >= 10f) "%.0f MB/s".format(speed) else "%.1f MB/s".format(speed)
    return " · " + rate + timeLeft(speed, session)
}

private fun timeLeft(speedMb: Float, session: TransferSession): String {
    val remaining = session.total - session.bytes
    if (session.total <= 0L || remaining <= 0L) return ""
    val seconds = (remaining / (speedMb * 1_000_000f)).toLong()
    return when {
        seconds <= 0L -> ""
        seconds < 60L -> " · $seconds s left"
        seconds < 3600L -> " · ${seconds / 60L} min left"
        else -> ""
    }
}

@Composable
private fun GlyphTileFill(
    fileName: String,
    accent: Color,
    progress: Float,
    outgoing: Boolean,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(13.dp))
            .background(
                Brush.linearGradient(
                    listOf(accent, accent.copy(alpha = 0.62f))
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        // Receiver: the glyph fills from the bottom like liquid as bytes land.
        if (!outgoing && progress > 0f) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .fillMaxHeight(progress.coerceIn(0f, 1f))
                    .background(Color.White.copy(alpha = 0.22f))
            )
        }
        FileTypeMark(
            mimeType = "",
            fileName = fileName,
            color = Color.White,
            modifier = Modifier.size(24.dp)
        )
    }
}

private fun statusText(session: TransferSession): String {
    val device = session.deviceName ?: "nearby phone"
    return when (session.phase) {
        TransferSession.Phase.HANDSHAKING -> "Connecting to $device"
        TransferSession.Phase.FLOWING -> if (session.outgoing) "Sending to $device" else "Receiving from $device"
        TransferSession.Phase.COMPLETED -> if (session.outgoing) "Sent" else "Received"
        TransferSession.Phase.FAILED -> "Could not finish"
    }
}

private fun humanSize(bytes: Long): String = when {
    bytes >= 1_000_000_000L -> "%.1f GB".format(bytes / 1_000_000_000.0)
    bytes >= 1_000_000L -> "%.1f MB".format(bytes / 1_000_000.0)
    bytes >= 1_000L -> "%.0f KB".format(bytes / 1_000.0)
    else -> "$bytes bytes"
}
