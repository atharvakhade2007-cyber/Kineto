package com.example.kineto.transfer

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.kineto.prefs.AppPreferences
import com.example.kineto.ui.components.FileTypeMark
import com.example.kineto.ui.components.TransferArrow
import com.example.kineto.ui.theme.AppMotion
import com.example.kineto.ui.theme.DarkInk
import com.example.kineto.ui.theme.DarkSurface
import com.example.kineto.ui.theme.LocalGroupedColors
import com.example.kineto.ui.theme.LocalTransferGlowColors
import kotlinx.coroutines.delay

private val PillSurface = DarkSurface
private val PillInk = DarkInk

/**
 * The compact NFC portal confirmation pill.
 *
 * Monochrome #1C1C1E capsule with a white arrow and the peer name. It stays for exactly
 * one second, pops in with a rubber spring and springs out. Long transfers keep running
 * in the foreground notification after the pill has gone.
 */
@Composable
fun TransferPill(
    sessionId: Long,
    outgoing: Boolean,
    peerName: String?,
    modifier: Modifier = Modifier,
    progress: Float = 0f,
    onDismissed: () -> Unit = {}
) {
    var visible by remember(sessionId) { mutableStateOf(true) }
    val shape = RoundedCornerShape(50)
    val peer = peerName?.trim()?.takeIf { it.isNotEmpty() } ?: "nearby phone"
    val label = if (outgoing) "Sending to $peer" else "Receiving from $peer"

    LaunchedEffect(sessionId) {
        delay(AirDropStyle.PORTAL_PILL_HOLD_MS)
        visible = false
    }
    LaunchedEffect(visible) {
        if (!visible) {
            delay(AirDropStyle.PORTAL_PILL_EXIT_MS + 30L)
            onDismissed()
        }
    }

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(120)) +
            scaleIn(animationSpec = AppMotion.bouncy, initialScale = 0.7f) +
            slideInVertically(animationSpec = AppMotion.bouncyOffset) { -it / 3 },
        exit = fadeOut(tween(AirDropStyle.PORTAL_PILL_EXIT_MS.toInt())) +
            scaleOut(animationSpec = AppMotion.pop, targetScale = 0.82f) +
            slideOutVertically(
                animationSpec = tween(
                    AirDropStyle.PORTAL_PILL_EXIT_MS.toInt(),
                    easing = AppMotion.glide
                )
            ) { -it },
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .width(IntrinsicSize.Max)
                .clip(shape)
                .background(PillSurface)
                .padding(horizontal = 18.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = if (outgoing) "\u2191" else "\u2193",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = PillInk
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = PillInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 240.dp)
                )
            }
            // The swallowed file pile becomes this tiny live progress rail; the
            // transfer itself keeps going in the foreground notification.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.5.dp)
                    .clip(RoundedCornerShape(50))
                    .background(PillInk.copy(alpha = 0.16f))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress.coerceIn(0.04f, 1f))
                        .height(2.5.dp)
                        .background(PillInk)
                )
            }
        }
    }
}

/**
 * The progress chip used by non-NFC phone transfers: glyph, name, percent and the rail.
 * It sits at the top of the screen and leaves the app usable. A tap opens the full view
 * again.
 */
@Composable
fun ProgressTransferPill(
    session: TransferSession,
    progress: Float,
    accent: Color,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier
) {
    val glow = LocalTransferGlowColors.current
    val grouped = LocalGroupedColors.current
    val reduceMotion = false
    val shape = RoundedCornerShape(22.dp)

    Row(
        modifier = modifier
            .clip(shape)
            .background(glow.capsuleScrim)
            .clickable(onClick = onToggle)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(grouped.cardSoft),
            contentAlignment = Alignment.Center
        ) {
            FileTypeMark(
                mimeType = "",
                color = grouped.ink,
                modifier = Modifier.size(15.dp),
                fileName = session.fileName
            )
        }

        Column(
            modifier = Modifier.widthIn(min = 96.dp, max = 190.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = session.fileName,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Text(
                    text = "${session.percent}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
            DataRail(
                progress = progress,
                outgoing = session.outgoing,
                accent = accent,
                completed = session.isTerminal,
                reduceMotion = reduceMotion,
                modifier = Modifier
                    .width(72.dp)
                    .height(9.dp)
            )
        }

        TransferArrow(outgoing = session.outgoing, color = accent)
    }
}
