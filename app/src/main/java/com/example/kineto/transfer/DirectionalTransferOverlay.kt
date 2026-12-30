package com.example.kineto.transfer

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import com.example.kineto.nearby.NearbyTransferManager
import com.example.kineto.prefs.AppPreferences
import com.example.kineto.ui.theme.CopperAccentDark
import com.example.kineto.ui.theme.DarkCanvas
import com.example.kineto.ui.theme.DarkInk
import com.example.kineto.ui.theme.DarkInkSecondary
import com.example.kineto.ui.theme.DarkRaised
import com.example.kineto.ui.theme.DarkSurface
import com.example.kineto.ui.theme.LocalAppDark
import com.example.kineto.ui.theme.LocalTransferGlowColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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

// ----------------------------------------------------------- NFC portal trigger

/**
 * The NFC-only Portal Warp trigger.
 *
 * Only the NFC handshake hooks call [markNfcTap]: sender in NearbyHome / TapShareActivity,
 * receiver in the card-emulation service. QR codes, Wi-Fi / LAN picks, Bluetooth Nearby
 * sends and the PC link never call it, so they never play the Portal Warp.
 *
 * The trigger waits for the next matching transfer session, claims its id once and keeps
 * a short memory of finished ids, so recomposition or activity recreation never replays
 * the burst for the same session.
 */
object PortalWarp {

    enum class Role(val outgoing: Boolean) {
        SENDING(true),
        RECEIVING(false)
    }

    data class Ticket(
        val sessionId: Long,
        val role: Role,
        val startedAtMs: Long
    )

    /** How long a tap may wait for the LAN session to start. Matches the trust window. */
    private const val PENDING_WINDOW_MS = 20_000L
    private const val FINISHED_MEMORY = 8

    private val lock = Any()
    private var pendingRole: Role? = null
    private var pendingAtMs = 0L
    private var ticket: Ticket? = null
    private val finished = ArrayDeque<Long>()

    /** Called only by the NFC handshake hooks, never by QR, Wi-Fi or Bluetooth. */
    fun markNfcTap(outgoing: Boolean) {
        synchronized(lock) {
            pendingRole = if (outgoing) Role.SENDING else Role.RECEIVING
            pendingAtMs = SystemClock.elapsedRealtime()
        }
    }

    /** Drops a pending tap before a non-NFC path starts, so it can never leak across. */
    fun cancelPending() {
        synchronized(lock) { pendingRole = null }
    }

    /** Returns the ticket for this session when it is the NFC handoff target. */
    fun claim(session: TransferSession): Ticket? {
        synchronized(lock) {
            ticket?.let { existing ->
                if (existing.sessionId == session.id) return existing
            }
            if (finished.contains(session.id)) return null
            val role = pendingRole ?: return null
            if (SystemClock.elapsedRealtime() - pendingAtMs > PENDING_WINDOW_MS) {
                pendingRole = null
                return null
            }
            if (role.outgoing != session.outgoing) return null
            pendingRole = null
            val created = Ticket(session.id, role, SystemClock.elapsedRealtime())
            ticket = created
            return created
        }
    }

    fun wasPortalSession(sessionId: Long): Boolean = synchronized(lock) {
        ticket?.sessionId == sessionId || finished.contains(sessionId)
    }

    fun isFinished(sessionId: Long): Boolean = synchronized(lock) {
        finished.contains(sessionId)
    }

    fun markFinished(sessionId: Long) {
        synchronized(lock) {
            if (!finished.contains(sessionId)) {
                finished.addLast(sessionId)
                while (finished.size > FINISHED_MEMORY) finished.removeFirst()
            }
        }
    }
}

private val PortalBase = DarkCanvas
private val PortalGrey = DarkInkSecondary
private val PortalCyan = DarkInk
private val PortalAccent = CopperAccentDark
private val PortalCardTop = DarkRaised
private val PortalCardBottom = DarkSurface

@Composable
fun DirectionalTransferOverlay(
    modifier: Modifier = Modifier,
    onPortalFinished: () -> Unit = {}
) {
    val session by NearbyTransferManager.session.collectAsState()
    val current = session ?: return

    // NFC handoff sessions get the one-shot Portal Warp; every other transfer keeps the
    // existing sheet hand-off and progress pill.
    val portalTicket = remember(current.id) { PortalWarp.claim(current) }
    if (portalTicket != null) {
        NfcPortalTransfer(
            session = current,
            ticket = portalTicket,
            modifier = modifier,
            onPortalFinished = onPortalFinished
        )
        return
    }
    if (PortalWarp.wasPortalSession(current.id)) return

    val glow = LocalTransferGlowColors.current
    val view = LocalView.current
    val phase = rememberUpdatedState(current.phase)
    val disableShareAnimations by AppPreferences.disablePeerShareAnimations.collectAsState()
    val skipShareAnimation = disableShareAnimations

    var seconds by remember(current.id) { mutableStateOf(0f) }
    var terminalAt by remember(current.id) { mutableStateOf(-1f) }
    var fullUntil by remember(current.id) {
        mutableStateOf(if (skipShareAnimation) 0f else AirDropStyle.FULL_STAGE_SECONDS)
    }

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
    val stageSpec = tween<Float>(if (skipShareAnimation) 0 else (AirDropStyle.PILL_FADE_SECONDS * 1000f).toInt())
    val fullAlpha by animateFloatAsState(if (full) 1f else 0f, stageSpec, label = "full-stage")
    val pillAlpha by animateFloatAsState(if (pillShown) 1f else 0f, stageSpec, label = "pill-stage")

    val exit = if (terminalAt < 0f) {
        0f
    } else {
        ((seconds - terminalAt - AirDropStyle.PILL_HOLD_SECONDS) / AirDropStyle.EXIT_SECONDS)
            .coerceIn(0f, 1f)
    }

    val dark = LocalAppDark.current
    val scrim = DarkCanvas.copy(alpha = if (dark) 0.88f else 0.62f)
    val ink = DarkInk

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
            reduceMotion = skipShareAnimation,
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
                ProgressTransferPill(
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

// ------------------------------------------------------ NFC portal warp sequence

@Composable
private fun NfcPortalTransfer(
    session: TransferSession,
    ticket: PortalWarp.Ticket,
    modifier: Modifier,
    onPortalFinished: () -> Unit
) {
    val sessionId = session.id
    val alreadyFinished = remember(sessionId) { PortalWarp.isFinished(sessionId) }
    val initialDelay = remember(sessionId) {
        (SystemClock.elapsedRealtime() - ticket.startedAtMs).coerceAtLeast(0L)
    }
    var animationDone by remember(sessionId) {
        mutableStateOf(alreadyFinished || initialDelay > 250L)
    }
    var pillVisible by remember(sessionId) { mutableStateOf(false) }
    var pillDone by remember(sessionId) { mutableStateOf(false) }
    val finishState = rememberUpdatedState(onPortalFinished)

    LaunchedEffect(sessionId) {
        if (alreadyFinished) {
            finishState.value()
            return@LaunchedEffect
        }
        val pillDelay = (AirDropStyle.PORTAL_PILL_START_MS - initialDelay).coerceAtLeast(0L)
        delay(pillDelay)
        pillVisible = true
    }
    LaunchedEffect(pillDone) {
        if (pillDone) finishState.value()
    }

    if (alreadyFinished || pillDone) return

    Box(modifier = modifier.fillMaxSize()) {
        if (!animationDone) {
            PortalWarpCanvas(
                sessionId = sessionId,
                sending = ticket.role == PortalWarp.Role.SENDING,
                cardCount = portalCardCount(session),
                modifier = Modifier.fillMaxSize(),
                onAnimationFinished = { animationDone = true }
            )
        }
        if (pillVisible && !pillDone) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .padding(top = 10.dp),
                contentAlignment = Alignment.TopCenter
            ) {
                TransferPill(
                    sessionId = sessionId,
                    outgoing = session.outgoing,
                    peerName = session.deviceName,
                    progress = if (session.isTerminal) 1f else session.progress.coerceIn(0f, 1f),
                    onDismissed = {
                        PortalWarp.markFinished(sessionId)
                        pillDone = true
                    }
                )
            }
        }
    }
}

/** How many stacked file cards the burst shows: one to three, read from the label. */
private fun portalCardCount(session: TransferSession): Int {
    val name = session.fileName.trim()
    val match = Regex("^(\\d+)\\s+files?", RegexOption.IGNORE_CASE).find(name)
    val parsed = match?.groupValues?.getOrNull(1)?.toIntOrNull()
    return when {
        parsed != null -> parsed.coerceIn(1, 3)
        name.startsWith("Incoming files", ignoreCase = true) -> 2
        name.startsWith("Preparing", ignoreCase = true) -> 2
        else -> 1
    }
}

@Composable
private fun PortalWarpCanvas(
    sessionId: Long,
    sending: Boolean,
    cardCount: Int,
    modifier: Modifier = Modifier,
    onAnimationFinished: () -> Unit
) {
    val opening = remember(sessionId) { Animatable(0f) }
    val flight = remember(sessionId) { Animatable(0f) }
    val collapse = remember(sessionId) { Animatable(0f) }
    val view = LocalView.current
    val finish = rememberUpdatedState(onAnimationFinished)

    LaunchedEffect(sessionId) {
        portalHaptic(view, stage = 0)
        val secondHaptic = launch {
            delay(AirDropStyle.PORTAL_HAPTIC_CLICK_MS)
            portalHaptic(view, stage = 1)
        }

        val started = SystemClock.elapsedRealtime()
        opening.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = AirDropStyle.PORTAL_OPEN_MS, easing = AirDropStyle.portalOpen)
        )
        if (sending) {
            flight.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = AirDropStyle.PORTAL_FLIGHT_MS,
                    easing = AirDropStyle.portalLaunch
                )
            )
        } else {
            flight.animateTo(targetValue = 1f, animationSpec = AirDropStyle.portalEmerge)
            val stageEnd = (AirDropStyle.PORTAL_OPEN_MS + AirDropStyle.PORTAL_FLIGHT_MS).toLong()
            val used = SystemClock.elapsedRealtime() - started
            if (used < stageEnd) delay(stageEnd - used)
        }
        collapse.animateTo(
            targetValue = 1f,
            animationSpec = tween(
                durationMillis = AirDropStyle.PORTAL_COLLAPSE_MS,
                easing = AirDropStyle.portalOpen
            )
        )
        secondHaptic.cancel()
        finish.value()
    }

    Canvas(modifier = modifier.fillMaxSize()) {
        drawPortalWarp(
            opening = opening.value,
            flight = flight.value,
            closing = collapse.value,
            sending = sending,
            cardCount = cardCount
        )
    }
}

/** Stage 1 + 2 + 3 of the Portal Warp, drawn in one hardware-accelerated Canvas pass. */
private fun DrawScope.drawPortalWarp(
    opening: Float,
    flight: Float,
    closing: Float,
    sending: Boolean,
    cardCount: Int
) {
    val widthPx = size.width
    val heightPx = size.height
    val cx = widthPx / 2f
    // The circular portal opens at the top center, then squashes into the small
    // horizontal progress bar where the confirmation pill lands.
    val portalCenter = Offset(cx, 80.dp.toPx())
    val barCenter = Offset(cx, 56.dp.toPx())
    val maxRadius = 74.dp.toPx()
    val barHalfWidth = 86.dp.toPx()
    val barHalfHeight = 5.dp.toPx()
    val open = opening.coerceIn(0f, 1f)
    val close = closing.coerceIn(0f, 1f)
    val morph = close * close * (3f - 2f * close)
    val fade = if (close > 0.82f) {
        (1f - (close - 0.82f) / 0.18f).coerceIn(0f, 1f)
    } else {
        1f
    }
    val alpha = (open * fade).coerceIn(0f, 1f)
    val flash = if (close > 0f) (1f - close * 2.2f).coerceIn(0f, 1f) else 0f
    val baseRadius = (maxRadius * open).coerceAtLeast(0f)
    val center = Offset(
        lerpF(portalCenter.x, barCenter.x, morph),
        lerpF(portalCenter.y, barCenter.y, morph)
    )
    val rx = lerpF(baseRadius, barHalfWidth * open, morph).coerceAtLeast(0f)
    val ry = lerpF(baseRadius, barHalfHeight * open, morph).coerceAtLeast(0f)

    // Subtle base scrim that fades out as the portal closes into the pill.
    if (open > 0.002f && close < 1f) {
        drawRect(PortalBase.copy(alpha = 0.22f * open * (1f - close)))
    }
    if (alpha <= 0.002f || rx <= 0.5f || ry <= 0.5f) return

    val portalSize = Size(rx * 2f, ry * 2f)
    val portalTopLeft = Offset(center.x - rx, center.y - ry)

    // Soft copper halo bleeding from the top-center portal (squashes with it).
    val haloRadius = maxOf(rx, ry) * 1.9f
    drawOval(
        brush = Brush.radialGradient(
            colors = listOf(
                PortalAccent.copy(alpha = (0.34f + 0.30f * flash) * alpha),
                PortalGrey.copy(alpha = 0.16f * alpha),
                Color.Transparent
            ),
            center = center,
            radius = haloRadius
        ),
        topLeft = Offset(center.x - haloRadius, center.y - haloRadius * 0.72f),
        size = Size(haloRadius * 2f, haloRadius * 1.44f)
    )

    // Sender files are drawn first so the portal maw swallows them as they arrive.
    if (sending && flight > 0f) {
        drawPortalCards(
            sending = true,
            flight = flight,
            closing = close,
            cardCount = cardCount,
            portalCenter = portalCenter,
            widthPx = widthPx,
            heightPx = heightPx
        )
    }

    // Dark circular maw with a copper-to-white inner rim; it becomes the progress bar.
    drawOval(
        brush = Brush.radialGradient(
            colors = listOf(
                PortalCardTop,
                PortalCardBottom,
                PortalBase
            ),
            center = center,
            radius = maxOf(rx, ry)
        ),
        topLeft = portalTopLeft,
        size = portalSize
    )
    drawOval(
        brush = Brush.radialGradient(
            colors = listOf(
                Color.Transparent,
                PortalAccent.copy(alpha = 0.28f * alpha),
                PortalCyan.copy(alpha = 0.58f * alpha)
            ),
            center = center,
            radius = maxOf(rx, ry) * 0.98f
        ),
        topLeft = portalTopLeft,
        size = portalSize
    )

    // Receiver files are drawn after the maw so they shoot out toward the screen.
    if (!sending && flight > 0f) {
        drawPortalCards(
            sending = false,
            flight = flight,
            closing = close,
            cardCount = cardCount,
            portalCenter = portalCenter,
            widthPx = widthPx,
            heightPx = heightPx
        )
    }

    // Small energy ticks around the rim, fading away as the circle becomes a bar.
    val tickAlpha = (alpha * (1f - morph)).coerceIn(0f, 1f)
    if (tickAlpha > 0.01f) {
        val tickCount = 12
        for (i in 0 until tickCount) {
            val angle = Math.toRadians((i * 360f / tickCount + flight * 90f).toDouble())
            val dir = Offset(
                kotlin.math.cos(angle).toFloat(),
                kotlin.math.sin(angle).toFloat()
            )
            val inner = Offset(center.x + dir.x * (rx + 7.dp.toPx()), center.y + dir.y * (ry + 7.dp.toPx()))
            val outer = inner + dir * (7.dp.toPx() + 9.dp.toPx() * flash) * open
            drawLine(
                brush = Brush.linearGradient(
                    colors = listOf(
                        PortalAccent.copy(alpha = (0.34f + 0.35f * flash) * tickAlpha),
                        PortalAccent.copy(alpha = 0f)
                    ),
                    start = inner,
                    end = outer
                ),
                start = inner,
                end = outer,
                strokeWidth = 2.dp.toPx(),
                cap = StrokeCap.Round
            )
        }
    }

    // Glowing rim: bright white head and tapering copper tail, rotating once.
    val ringWidth = (5.5.dp.toPx() + 2.5.dp.toPx() * flash) * open * (1f - morph * 0.35f)
    if (ringWidth > 0.4f) {
        val glow = ringWidth * 0.85f
        drawOval(
            color = PortalAccent.copy(alpha = 0.32f * alpha),
            topLeft = Offset(center.x - rx - glow, center.y - ry - glow),
            size = Size((rx + glow) * 2f, (ry + glow) * 2f),
            style = Stroke(width = ringWidth * 1.9f)
        )
        withTransform({
            rotate(degrees = 45f * open + 140f * flight - 50f * close, pivot = center)
        }) {
            drawOval(
                brush = Brush.sweepGradient(
                    colors = listOf(
                        PortalAccent.copy(alpha = 0.55f * alpha),
                        PortalCyan.copy(alpha = 0.95f * alpha),
                        PortalCyan.copy(alpha = (0.80f + 0.20f * flash) * alpha),
                        PortalCyan.copy(alpha = 0.90f * alpha),
                        PortalAccent.copy(alpha = 0.55f * alpha)
                    ),
                    center = center
                ),
                topLeft = portalTopLeft,
                size = portalSize,
                style = Stroke(width = ringWidth, cap = StrokeCap.Round)
            )
        }
        drawOval(
            color = PortalCyan.copy(alpha = (0.45f + 0.45f * flash) * alpha),
            topLeft = portalTopLeft,
            size = portalSize,
            style = Stroke(width = ringWidth * 0.32f)
        )
    }
}

/** File cards swallowed by the portal (sender) or thrown out of it (receiver). */
private fun DrawScope.drawPortalCards(
    sending: Boolean,
    flight: Float,
    closing: Float,
    cardCount: Int,
    portalCenter: Offset,
    widthPx: Float,
    heightPx: Float
) {
    val count = cardCount.coerceIn(1, 3)
    val cardW = 68.dp.toPx()
    val cardH = 88.dp.toPx()
    val cx = widthPx / 2f

    for (index in 0 until count) {
        val stagger = index * 0.07f
        val localRaw = ((flight - stagger) / (1f - stagger)).coerceAtLeast(0f)
        if (localRaw <= 0f) continue
        val fanX = (index - (count - 1) / 2f) * 18.dp.toPx()
        val fanY = index * 7.dp.toPx()

        if (sending) {
            val local = localRaw.coerceIn(0f, 1f)
            val start = Offset(cx + fanX, heightPx * 0.64f + fanY)
            // Converge into the portal center with a slight inward swirl.
            val swirl = kotlin.math.sin(local * Math.PI).toFloat() *
                ((index - (count - 1) / 2f) * 22.dp.toPx())
            val pos = Offset(
                lerpF(start.x, portalCenter.x, local) + swirl,
                lerpF(start.y, portalCenter.y, local)
            )
            val shrink = local * local
            val scale = lerpF(1f, 0.08f, shrink)
            val alpha = if (local < 0.78f) 1f else (1f - (local - 0.78f) / 0.22f).coerceIn(0f, 1f)
            val rotation = (index - (count - 1) / 2f) * -5f +
                local * 200f * (if (index % 2 == 0) 1f else -1f)

            // Copper suction streaks below the card, pulling up toward the portal.
            val trailLen = (32.dp.toPx() + 150.dp.toPx() * local) * (1f - local * 0.35f)
            val trailTop = pos.y + cardH * scale * 0.34f
            val trailAlpha = local * 0.55f * alpha
            if (trailLen > 1f && trailAlpha > 0.01f) {
                for (lane in -1..1) {
                    val sx = pos.x + lane * cardW * scale * 0.24f
                    drawLine(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                PortalAccent.copy(alpha = 0.55f * trailAlpha),
                                PortalAccent.copy(alpha = 0f)
                            ),
                            startY = trailTop,
                            endY = trailTop + trailLen
                        ),
                        start = Offset(sx, trailTop),
                        end = Offset(sx, trailTop + trailLen),
                        strokeWidth = (if (lane == 0) 5.dp.toPx() else 2.4.dp.toPx()) *
                            (0.55f + 0.45f * local),
                        cap = StrokeCap.Round
                    )
                }
            }
            withTransform({
                translate(left = pos.x, top = pos.y)
                rotate(degrees = rotation, pivot = Offset.Zero)
                scale(scaleX = scale, scaleY = scale, pivot = Offset.Zero)
            }) {
                drawFileCard(widthPx = cardW, heightPx = cardH, glow = local)
            }
        } else {
            // Spring value may overshoot 1: let the card bounce past its slot, then settle.
            val local = localRaw.coerceIn(0f, 1.15f)
            val target = Offset(cx + fanX, heightPx * 0.56f + fanY)
            val run = local.coerceIn(0f, 1.15f)
            // As the portal closes into the progress bar, the thrown files sink into
            // the device and fade away instead of vanishing abruptly at the end.
            val sink = closing * 30.dp.toPx()
            val pos = Offset(
                lerpF(portalCenter.x, target.x, run),
                lerpF(portalCenter.y, target.y, run) + sink
            )
            val settle = local.coerceIn(0f, 1f)
            val scaleBase = lerpF(0.12f, 1f, local.coerceIn(0f, 1.06f))
            val scaleX = scaleBase
            val scaleY = scaleBase * lerpF(1.12f, 1f, settle)
            val alpha = (localRaw * 2.4f).coerceIn(0f, 1f) *
                (1f - closing).coerceIn(0f, 1f)
            val rotation = (index - (count - 1) / 2f) * -6f + (1f - settle) * -40f

            // Copper emission trail from the portal down to the card.
            val cardTop = pos.y - cardH * scaleY * 0.42f
            val trailLen = (24.dp.toPx() + 110.dp.toPx() * settle) * settle
            val trailAlpha = settle * 0.5f * alpha
            if (trailLen > 1f && trailAlpha > 0.01f) {
                for (lane in -1..1) {
                    val sx = pos.x + lane * cardW * scaleX * 0.24f
                    drawLine(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                PortalAccent.copy(alpha = 0f),
                                PortalAccent.copy(alpha = 0.5f * trailAlpha)
                            ),
                            startY = cardTop - trailLen,
                            endY = cardTop
                        ),
                        start = Offset(sx, cardTop - trailLen),
                        end = Offset(sx, cardTop),
                        strokeWidth = if (lane == 0) 4.5.dp.toPx() else 2.2.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                }
            }
            withTransform({
                translate(left = pos.x, top = pos.y)
                rotate(degrees = rotation, pivot = Offset.Zero)
                scale(scaleX = scaleX, scaleY = scaleY, pivot = Offset.Zero)
            }) {
                drawFileCard(widthPx = cardW, heightPx = cardH, glow = settle, fade = alpha)
            }
        }
    }
}

/** One rounded-rectangle file silhouette with a white rim-light and a file badge icon. */
private fun DrawScope.drawFileCard(
    widthPx: Float,
    heightPx: Float,
    glow: Float,
    fade: Float = 1f
) {
    val halfW = widthPx / 2f
    val halfH = heightPx / 2f
    val corner = 14.dp.toPx()
    val radius = CornerRadius(corner, corner)
    val face = fade.coerceIn(0f, 1f)
    fun tint(color: Color, alpha: Float): Color =
        color.copy(alpha = (color.alpha * alpha * face).coerceIn(0f, 1f))

    // Soft copper halo around the card, with an ink face and rim.
    drawRoundRect(
        color = tint(PortalAccent, 0.13f + 0.20f * glow),
        topLeft = Offset(-halfW - 4.dp.toPx(), -halfH - 4.dp.toPx()),
        size = Size(widthPx + 8.dp.toPx(), heightPx + 8.dp.toPx()),
        cornerRadius = CornerRadius(corner + 4.dp.toPx())
    )
    // Card body.
    drawRoundRect(
        brush = Brush.linearGradient(
            colors = listOf(
                tint(PortalCardTop, 0.98f),
                tint(PortalCardBottom, 0.98f)
            ),
            start = Offset(-halfW, -halfH),
            end = Offset(halfW, halfH)
        ),
        topLeft = Offset(-halfW, -halfH),
        size = Size(widthPx, heightPx),
        cornerRadius = radius
    )
    // Copper-to-ink rim-light border.
    drawRoundRect(
        brush = Brush.linearGradient(
            colors = listOf(
                tint(PortalAccent, 0.95f),
                tint(PortalCyan, 0.45f),
                tint(PortalGrey, 0.85f)
            ),
            start = Offset(-halfW, -halfH),
            end = Offset(halfW, halfH)
        ),
        topLeft = Offset(-halfW, -halfH),
        size = Size(widthPx, heightPx),
        cornerRadius = radius,
        style = Stroke(width = 1.4.dp.toPx() + 0.5.dp.toPx() * glow)
    )

    // File badge icon: rounded copper tile with a tiny document mark.
    val padX = widthPx * 0.18f
    val badge = widthPx * 0.30f
    val badgeLeft = -halfW + padX
    val badgeTop = -halfH + heightPx * 0.22f
    drawRoundRect(
        brush = Brush.linearGradient(
            colors = listOf(
                tint(PortalAccent, 0.95f),
                tint(PortalGrey, 0.95f)
            ),
            start = Offset(badgeLeft, badgeTop),
            end = Offset(badgeLeft + badge, badgeTop + badge)
        ),
        topLeft = Offset(badgeLeft, badgeTop),
        size = Size(badge, badge),
        cornerRadius = CornerRadius(badge * 0.28f)
    )
    val docW = badge * 0.44f
    val docH = badge * 0.54f
    val docLeft = badgeLeft + (badge - docW) / 2f
    val docTop = badgeTop + (badge - docH) / 2f
    drawRoundRect(
        color = tint(PortalBase, 0.92f),
        topLeft = Offset(docLeft, docTop),
        size = Size(docW, docH),
        cornerRadius = CornerRadius(docW * 0.16f)
    )
    drawLine(
        color = tint(PortalCyan, 0.85f),
        start = Offset(docLeft + docW * 0.22f, docTop + docH * 0.36f),
        end = Offset(docLeft + docW * 0.78f, docTop + docH * 0.36f),
        strokeWidth = 1.2.dp.toPx(),
        cap = StrokeCap.Round
    )
    drawLine(
        color = tint(PortalCyan, 0.85f),
        start = Offset(docLeft + docW * 0.22f, docTop + docH * 0.64f),
        end = Offset(docLeft + docW * 0.62f, docTop + docH * 0.64f),
        strokeWidth = 1.2.dp.toPx(),
        cap = StrokeCap.Round
    )

    // Subtle content rules below the badge.
    val lineColor = tint(PortalCyan, 0.18f)
    val lineHeight = 2.2.dp.toPx()
    var lineY = -halfH + heightPx * 0.60f
    val rules = floatArrayOf(0.64f, 0.50f, 0.36f)
    for (fraction in rules) {
        drawRoundRect(
            color = lineColor,
            topLeft = Offset(-halfW + padX, lineY),
            size = Size(widthPx * fraction, lineHeight),
            cornerRadius = CornerRadius(lineHeight)
        )
        lineY += heightPx * 0.085f
    }
}

private fun lerpF(start: Float, stop: Float, fraction: Float): Float =
    start + (stop - start) * fraction

// --------------------------------------------------------------- silent haptics

/**
 * Two-stage silent haptic with zero audio: a tick as the portal opens, then a click as
 * the files cross. Uses the window's own View.performHapticFeedback first; when the view
 * reports no feedback (or on unsupported hardware) it falls back to API 30+ silent
 * VibrationEffect.Composition PRIMITIVE_TICK / PRIMITIVE_CLICK, then short one-shots.
 * No ToneGenerator, MediaPlayer or SoundPool is used anywhere.
 */
private fun portalHaptic(view: View, stage: Int) {
    val feedback = if (stage == 0) {
        HapticFeedbackConstants.CLOCK_TICK
    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        HapticFeedbackConstants.CONFIRM
    } else {
        HapticFeedbackConstants.KEYBOARD_TAP
    }
    val performed = runCatching { view.performHapticFeedback(feedback) }.getOrDefault(false)
    if (performed) return

    runCatching {
        val context = view.context
        val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)
                ?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
        if (vibrator == null || !vibrator.hasVibrator()) return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val primitive = if (stage == 0) {
                VibrationEffect.Composition.PRIMITIVE_TICK
            } else {
                VibrationEffect.Composition.PRIMITIVE_CLICK
            }
            val scale = if (stage == 0) 0.7f else 1.0f
            val supported = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                vibrator.areAllPrimitivesSupported(primitive)
            } else {
                true
            }
            if (supported) {
                vibrator.vibrate(
                    VibrationEffect.startComposition()
                        .addPrimitive(primitive, scale)
                        .compose()
                )
            } else {
                vibrator.vibrate(
                    VibrationEffect.createOneShot(
                        if (stage == 0) 18L else 32L,
                        if (stage == 0) 140 else 230
                    )
                )
            }
        } else {
            vibrator.vibrate(
                VibrationEffect.createOneShot(
                    if (stage == 0) 18L else 32L,
                    if (stage == 0) 140 else 230
                )
            )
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
