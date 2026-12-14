package com.example.kineto.transfer

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import com.example.kineto.nearby.NearbyTransferManager
import com.example.kineto.prefs.AppPreferences
import com.example.kineto.ui.theme.LocalAppDark
import com.example.kineto.ui.theme.LocalTransferGlowColors

/**
 * The transfer animation in two stages.
 *
 * Full: for the first moment the sheet lifts off and leaves, over a flat scrim.
 * Pill: the sheet becomes a small chip at the top of the screen, so the app is usable again.
 *
 * A tap on the pill opens the full view for one more moment; a tap on the full view closes
 * it at once. A big file hides the pill after one second, so the top of the app stays
 * usable for the rest of the transfer. When the transfer ends the pill shows the result,
 * then fades out.
 */
private const val BIG_TRANSFER_BYTES = 25L * 1024 * 1024

/** How long the pill stays for a big file before it makes room again. */
private const val BIG_PILL_SECONDS = 1f

@Composable
fun DirectionalTransferOverlay(modifier: Modifier = Modifier) {
    val session by NearbyTransferManager.session.collectAsState()
    val current = session ?: return

    val glow = LocalTransferGlowColors.current
    val view = LocalView.current
    val phase = rememberUpdatedState(current.phase)
    val reduceMotion by AppPreferences.reduceMotion.collectAsState()

    var seconds by remember(current.id) { mutableStateOf(0f) }
    var terminalAt by remember(current.id) { mutableStateOf(-1f) }
    var fullUntil by remember(current.id) { mutableStateOf(AirDropStyle.FULL_STAGE_SECONDS) }

    LaunchedEffect(current.id) {
        val first = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val elapsed = (now - first) / 1_000_000_000f
            seconds = elapsed
            val target = phase.value
            if (target == TransferSession.Phase.COMPLETED || target == TransferSession.Phase.FAILED) {
                if (terminalAt < 0f) {
                    terminalAt = elapsed
                    confirmHaptic(view)
                }
                if (elapsed - terminalAt >= AirDropStyle.PILL_HOLD_SECONDS + AirDropStyle.EXIT_SECONDS) {
                    NearbyTransferManager.dismissSession(current.id)
                    break
                }
            }
        }
    }

    val accent = when (current.phase) {
        TransferSession.Phase.FAILED -> MaterialTheme.colorScheme.error
        TransferSession.Phase.COMPLETED -> glow.success
        else -> glow.wave
    }
    val progress = when (current.phase) {
        TransferSession.Phase.HANDSHAKING -> 0.05f
        TransferSession.Phase.COMPLETED, TransferSession.Phase.FAILED -> 1f
        else -> current.progress.coerceIn(0.02f, 0.99f)
    }

    val full = terminalAt < 0f && seconds < fullUntil
    // A long transfer clears the top of the screen after one second, and the result comes
    // back when it ends.
    val pillHidesAt = if (current.total >= BIG_TRANSFER_BYTES) {
        AirDropStyle.FULL_STAGE_SECONDS + BIG_PILL_SECONDS
    } else {
        Float.MAX_VALUE
    }
    val pillShown = !full && (terminalAt >= 0f || seconds < pillHidesAt)
    val stageSpec = tween<Float>(if (reduceMotion) 0 else (AirDropStyle.PILL_FADE_SECONDS * 1000f).toInt())
    val fullAlpha by animateFloatAsState(if (full) 1f else 0f, stageSpec, label = "full-stage")
    val pillAlpha by animateFloatAsState(if (pillShown) 1f else 0f, stageSpec, label = "pill-stage")

    val exit = if (terminalAt < 0f) {
        0f
    } else {
        ((seconds - terminalAt - AirDropStyle.PILL_HOLD_SECONDS) / AirDropStyle.EXIT_SECONDS)
            .coerceIn(0f, 1f)
    }

    val dark = LocalAppDark.current
    val scrim = if (dark) {
        Color(0xFF0A1128).copy(alpha = 0.88f)
    } else {
        Color(0xFF172854).copy(alpha = 0.62f)
    }
    val ink = Color(0xFF111C3D)

    Box(modifier = modifier.fillMaxSize()) {
        AmbientBackdrop(
            seconds = seconds,
            progress = progress,
            accent = accent,
            ink = ink,
            scrim = scrim,
            scrimAlpha = fullAlpha,
            outgoing = current.outgoing,
            completed = current.isTerminal,
            completedAt = terminalAt,
            reduceMotion = reduceMotion,
            modifier = Modifier.fillMaxSize()
        )

        if (fullAlpha > 0.01f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = fullAlpha }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { fullUntil = 0f },
                contentAlignment = Alignment.Center
            ) {
                TransferHud(session = current, progress = progress, accent = accent)
            }
        }

        if (pillAlpha > 0.01f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .padding(top = 56.dp),
                contentAlignment = Alignment.TopCenter
            ) {
                TransferPill(
                    session = current,
                    progress = progress,
                    accent = accent,
                    onToggle = { fullUntil = seconds + AirDropStyle.FULL_STAGE_SECONDS },
                    modifier = Modifier.graphicsLayer { alpha = pillAlpha * (1f - exit) }
                )
            }
        }
    }
}

private fun confirmHaptic(view: View) {
    view.performHapticFeedback(
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.CONFIRM
        } else {
            HapticFeedbackConstants.VIRTUAL_KEY
        }
    )
}
