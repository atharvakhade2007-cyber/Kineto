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

private val PortalNavy = Color(0xFF0A1128)
private val PortalCobalt = Color(0xFF2563EB)
private val PortalCyan = Color(0xFF38BDF8)
private val PortalCardTop = Color(0xFF16234A)
private val PortalCardBottom = Color(0xFF0E1836)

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
    val slit = remember(sessionId) { Animatable(0f) }
    val flight = remember(sessionId) { Animatable(0f) }
    val collapse = remember(sessionId) { Animatable(0f) }
    val context = LocalContext.current
    val view = LocalView.current
    val finish = rememberUpdatedState(onAnimationFinished)

    LaunchedEffect(sessionId) {
        portalHaptic(context, view, stage = 0)
        val secondHaptic = launch {
            delay(AirDropStyle.PORTAL_HAPTIC_CLICK_MS)
            portalHaptic(context, view, stage = 1)
        }

        val started = SystemClock.elapsedRealtime()
        slit.animateTo(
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
            slit = slit.value,
            flight = flight.value,
            collapse = collapse.value,
            sending = sending,
            cardCount = cardCount
        )
    }
}

/** Stage 1 + 2 + 3 of the Portal Warp, drawn in one hardware-accelerated Canvas pass. */
private fun DrawScope.drawPortalWarp(
    slit: Float,
    flight: Float,
    collapse: Float,
    sending: Boolean,
    cardCount: Int
) {
    val widthPx = size.width
    val heightPx = size.height
    val cx = widthPx / 2f
    val slitY = 30.dp.toPx()
    val opening = slit.coerceIn(0f, 1f)
    val closing = collapse.coerceIn(0f, 1f)

    // Subtle 25% Midnight Navy scrim while the burst runs, fading out as it closes.
    val scrimAlpha = if (closing > 0f) (1f - closing).coerceIn(0f, 1f) else 1f
    drawRect(PortalNavy.copy(alpha = 0.25f * scrimAlpha))

    val halfWidth = AirDropStyle.PORTAL_SLIT_MAX_DP.dp.toPx() * 0.5f * opening * (1f - closing)
    val portalAlpha = (opening * (1f - closing)).coerceIn(0f, 1f)
    val flash = if (closing > 0f) (1f - closing * 2.2f).coerceIn(0f, 1f) else 0f
    if (portalAlpha <= 0.002f) return

    // Soft halo behind the slit.
    val glowRadius = halfWidth * 1.8f + 40.dp.toPx()
    val glowCenterY = slitY + 2.dp.toPx()
    drawOval(
        brush = Brush.radialGradient(
            colors = listOf(
                PortalCyan.copy(alpha = (0.42f + 0.40f * flash) * portalAlpha),
                PortalCobalt.copy(alpha = 0.18f * portalAlpha),
                Color.Transparent
            ),
            center = Offset(cx, glowCenterY),
            radius = glowRadius
        ),
        topLeft = Offset(cx - glowRadius, glowCenterY - glowRadius * 0.45f),
        size = Size(glowRadius * 2f, glowRadius * 0.9f)
    )

    // Downward volumetric light cone: Sky Cyan into Electric Cobalt.
    val coneHeight = heightPx * 0.48f
    val coneTopHalf = halfWidth * 0.95f
    val coneBottomHalf = halfWidth * 1.9f + 48.dp.toPx()
    val cone = Path().apply {
        moveTo(cx - coneTopHalf, slitY)
        lineTo(cx + coneTopHalf, slitY)
        lineTo(cx + coneBottomHalf, slitY + coneHeight)
        lineTo(cx - coneBottomHalf, slitY + coneHeight)
        close()
    }
    drawPath(
        path = cone,
        brush = Brush.verticalGradient(
            colors = listOf(
                PortalCyan.copy(alpha = (0.34f + 0.24f * flash) * portalAlpha),
                PortalCyan.copy(alpha = 0.14f * portalAlpha),
                PortalCobalt.copy(alpha = 0.08f * portalAlpha),
                PortalCobalt.copy(alpha = 0f)
            ),
            startY = slitY,
            endY = slitY + coneHeight
        )
    )

    // Files stay inside the screen below the slit; the slit edge cuts them as they cross.
    val count = cardCount.coerceIn(1, 3)
    val cardW = 78.dp.toPx()
    val cardH = 100.dp.toPx()
    val centerFraction = if (sending) 0.54f else 0.52f
    clipRect(
        left = 0f,
        top = slitY + 2.dp.toPx(),
        right = widthPx,
        bottom = heightPx
    ) {
        for (index in 0 until count) {
            val stagger = index * 0.07f
            val localRaw = ((flight - stagger) / (1f - stagger)).coerceAtLeast(0f)
            if (localRaw <= 0f) continue
            val local = if (sending) localRaw.coerceAtMost(1f) else localRaw.coerceAtMost(1.08f)
            val settle = local.coerceIn(0f, 1f)
            val fanX = (index - (count - 1) / 2f) * 16.dp.toPx()
            val fanY = index * 6.dp.toPx()

            val pos: Offset
            val scaleX: Float
            val scaleY: Float
            val rotation: Float
            if (sending) {
                val start = Offset(cx + fanX, heightPx * centerFraction + fanY)
                val target = Offset(cx + fanX * 0.12f, slitY - cardH * 0.65f)
                pos = Offset(
                    lerpF(start.x, target.x, local),
                    lerpF(start.y, target.y, local)
                )
                // Elongate along Y and narrow slightly for kinetic speed.
                scaleX = 1f - 0.08f * local
                scaleY = 1f + 0.18f * local
                rotation = (index - (count - 1) / 2f) * -4f * (1f - local * 0.7f)

                // Fading cyan light streaks trailing below each card.
                val trailLen = (36.dp.toPx() + 170.dp.toPx() * local) * settle
                val trailTop = pos.y + cardH * scaleY * 0.42f
                val trailAlpha = local * 0.62f
                if (trailLen > 1f && trailAlpha > 0.01f) {
                    for (lane in -1..1) {
                        val sx = pos.x + lane * cardW * 0.24f
                        drawLine(
                            brush = Brush.verticalGradient(
                                colors = listOf(
                                    PortalCyan.copy(alpha = 0.55f * trailAlpha),
                                    PortalCyan.copy(alpha = 0f)
                                ),
                                startY = trailTop,
                                endY = trailTop + trailLen
                            ),
                            start = Offset(sx, trailTop),
                            end = Offset(sx, trailTop + trailLen),
                            strokeWidth = (if (lane == 0) 5.dp.toPx() else 2.5.dp.toPx()) *
                                (0.55f + 0.45f * local),
                            cap = StrokeCap.Round
                        )
                    }
                }
            } else {
                val start = Offset(cx + fanX * 0.15f, slitY - cardH * 0.575f)
                val end = Offset(cx + fanX, heightPx * centerFraction + fanY)
                pos = Offset(
                    lerpF(start.x, end.x, local),
                    lerpF(start.y, end.y, local)
                )
                // Starts stretched, settles back to normal size with the spring.
                scaleX = lerpF(0.94f, 1f, settle)
                scaleY = lerpF(1.15f, 1f, settle)
                rotation = lerpF(
                    (index - (count - 1) / 2f) * -6f,
                    (index - (count - 1) / 2f) * 5f,
                    settle
                )

                // Soft cyan streaks trailing upward behind the emerging card.
                val cardTop = pos.y - cardH * scaleY * 0.42f
                val trailLen = (28.dp.toPx() + 120.dp.toPx() * settle) * settle
                val trailAlpha = settle * 0.5f
                if (trailLen > 1f && trailAlpha > 0.01f) {
                    for (lane in -1..1) {
                        val sx = pos.x + lane * cardW * 0.24f
                        drawLine(
                            brush = Brush.verticalGradient(
                                colors = listOf(
                                    PortalCyan.copy(alpha = 0f),
                                    PortalCyan.copy(alpha = 0.5f * trailAlpha)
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
            }

            withTransform({
                translate(left = pos.x, top = pos.y)
                rotate(degrees = rotation, pivot = Offset.Zero)
                scale(scaleX = scaleX, scaleY = scaleY, pivot = Offset.Zero)
            }) {
                drawFileCard(
                    widthPx = cardW,
                    heightPx = cardH,
                    glow = if (sending) local else settle
                )
            }
        }
    }

    // The top bezel slit: a smiling curve that wraps below the punch-hole area.
    val curve = 8.dp.toPx() * opening
    val slitPath = Path().apply {
        moveTo(cx - halfWidth, slitY)
        quadraticBezierTo(cx, slitY + curve, cx + halfWidth, slitY)
    }
    drawPath(
        path = slitPath,
        color = PortalCobalt.copy(alpha = 0.55f * portalAlpha),
        style = Stroke(width = 18.dp.toPx(), cap = StrokeCap.Round)
    )
    drawPath(
        path = slitPath,
        color = PortalCyan.copy(alpha = (0.85f + 0.15f * flash) * portalAlpha),
        style = Stroke(
            width = 7.dp.toPx() + 3.dp.toPx() * flash,
            cap = StrokeCap.Round
        )
    )
    drawPath(
        path = slitPath,
        color = Color.White.copy(alpha = (0.55f + 0.45f * flash) * portalAlpha),
        style = Stroke(
            width = (2.2f + 1.8f * flash).dp.toPx(),
            cap = StrokeCap.Round
        )
    )
}

/** One rounded-rectangle file silhouette with cyan rim-light and a file badge icon. */
private fun DrawScope.drawFileCard(
    widthPx: Float,
    heightPx: Float,
    glow: Float
) {
    val halfW = widthPx / 2f
    val halfH = heightPx / 2f
    val corner = 14.dp.toPx()
    val radius = CornerRadius(corner, corner)

    // Soft cyan rim halo around the card.
    drawRoundRect(
        color = PortalCyan.copy(alpha = 0.13f + 0.20f * glow),
        topLeft = Offset(-halfW - 4.dp.toPx(), -halfH - 4.dp.toPx()),
        size = Size(widthPx + 8.dp.toPx(), heightPx + 8.dp.toPx()),
        cornerRadius = CornerRadius(corner + 4.dp.toPx())
    )
    // Card body.
    drawRoundRect(
        brush = Brush.linearGradient(
            colors = listOf(PortalCardTop.copy(alpha = 0.98f), PortalCardBottom.copy(alpha = 0.98f)),
            start = Offset(-halfW, -halfH),
            end = Offset(halfW, halfH)
        ),
        topLeft = Offset(-halfW, -halfH),
        size = Size(widthPx, heightPx),
        cornerRadius = radius
    )
    // Cyan rim-light border.
    drawRoundRect(
        brush = Brush.linearGradient(
            colors = listOf(
                PortalCyan.copy(alpha = 0.95f),
                PortalCyan.copy(alpha = 0.35f),
                PortalCobalt.copy(alpha = 0.85f)
            ),
            start = Offset(-halfW, -halfH),
            end = Offset(halfW, halfH)
        ),
        topLeft = Offset(-halfW, -halfH),
        size = Size(widthPx, heightPx),
        cornerRadius = radius,
        style = Stroke(width = 1.4.dp.toPx() + 0.5.dp.toPx() * glow)
    )

    // File badge icon: rounded cyan-cobalt tile with a tiny document mark.
    val padX = widthPx * 0.18f
    val badge = widthPx * 0.30f
    val badgeLeft = -halfW + padX
    val badgeTop = -halfH + heightPx * 0.22f
    drawRoundRect(
        brush = Brush.linearGradient(
            colors = listOf(PortalCyan.copy(alpha = 0.95f), PortalCobalt.copy(alpha = 0.95f)),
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
        color = PortalNavy.copy(alpha = 0.92f),
        topLeft = Offset(docLeft, docTop),
        size = Size(docW, docH),
        cornerRadius = CornerRadius(docW * 0.16f)
    )
    drawLine(
        color = Color.White.copy(alpha = 0.85f),
        start = Offset(docLeft + docW * 0.22f, docTop + docH * 0.36f),
        end = Offset(docLeft + docW * 0.78f, docTop + docH * 0.36f),
        strokeWidth = 1.2.dp.toPx(),
        cap = StrokeCap.Round
    )
    drawLine(
        color = Color.White.copy(alpha = 0.85f),
        start = Offset(docLeft + docW * 0.22f, docTop + docH * 0.64f),
        end = Offset(docLeft + docW * 0.62f, docTop + docH * 0.64f),
        strokeWidth = 1.2.dp.toPx(),
        cap = StrokeCap.Round
    )

    // Subtle content rules below the badge.
    val lineColor = Color.White.copy(alpha = 0.18f)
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
 * Two-stage haptic with zero sound. API 30+ uses VibrationEffect.Composition primitives
 * (tick at 0 ms, click at 450 ms); older or unsupported phones use short one-shots.
 * If the app has no vibration permission, the window's own haptic feedback is the
 * fallback. No ToneGenerator, MediaPlayer or SoundPool is used anywhere.
 */
private fun portalHaptic(context: Context, view: View, stage: Int) {
    // The framework's PRIMITIVE_TICK / PRIMITIVE_CLICK window constants are newer than
    // compileSdk 34, so the same two silent primitives go through VibrationEffect
    // Composition (API 30+). If the phone does not support them, or vibration is
    // blocked, the window's own silent haptic feedback is the fallback. No audio is used.
    val vibrated = runCatching {
        val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)
                ?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
        if (vibrator == null || !vibrator.hasVibrator()) return@runCatching false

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
                val effect = VibrationEffect.startComposition()
                    .addPrimitive(primitive, scale)
                    .compose()
                vibrator.vibrate(effect)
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
        true
    }.getOrDefault(false)

    if (!vibrated) {
        val fallback = if (stage == 0) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                HapticFeedbackConstants.TEXT_HANDLE_MOVE
            } else {
                HapticFeedbackConstants.VIRTUAL_KEY
            }
        } else {
            HapticFeedbackConstants.LONG_PRESS
        }
        view.performHapticFeedback(fallback)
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
