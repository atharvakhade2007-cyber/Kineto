package com.example.kineto.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate as rotateCanvas
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.kineto.nearby.NearbyTransferManager
import com.example.kineto.network.LanPeer
import com.example.kineto.prefs.AppPreferences
import com.example.kineto.ui.theme.LocalGroupedColors

private val LaserCyan = Color(0xFF38BDF8)
private val LaserCobalt = Color(0xFF2563EB)

/**
 * Nearby receivers as bubbles, the AirDrop way: tap the phone you want to send to.
 *
 * There are no radar waves or sonar rings in the background. When the user picks a
 * tile, a circular laser trace runs around that tile's border only, then clears when
 * the pick is done.
 */
@Composable
fun DeviceRadar(
    devices: List<NearbyTransferManager.Device>,
    searching: Boolean,
    onPick: (NearbyTransferManager.Device) -> Unit,
    modifier: Modifier = Modifier,
    peers: List<LanPeer> = emptyList(),
    onPickPeer: (LanPeer) -> Unit = {},
    selectedPeerId: String? = null,
    selectedDeviceId: String? = null
) {
    val grouped = LocalGroupedColors.current

    if (devices.isEmpty() && peers.isEmpty()) {
        Row(
            modifier = modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            SearchingSpinner(active = searching)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = if (searching) "Looking for phones…" else "No phones yet",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = "Open Kineto on the other phone and keep receiving on.",
                    style = MaterialTheme.typography.bodySmall,
                    color = grouped.onPill
                )
            }
        }
        return
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Wi-Fi peers come first: they are the faster path and need no Bluetooth.
        peers.forEach { peer ->
            val selected = selectedPeerId != null && selectedPeerId == peer.id
            Column(
                modifier = Modifier.width(78.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                DeviceTile(
                    label = peer.name.take(1).uppercase(),
                    selected = selected,
                    borderColor = grouped.brand,
                    borderWidth = if (selected) 1.6.dp else 1.dp,
                    background = grouped.brandSoft,
                    onClick = { onPickPeer(peer) }
                )
                Text(
                    text = peer.name,
                    style = MaterialTheme.typography.labelSmall,
                    color = grouped.brand,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 6.dp)
                )
                Text(
                    text = "Wi-Fi",
                    style = MaterialTheme.typography.labelSmall,
                    color = grouped.onPill
                )
            }
        }
        devices.forEach { device ->
            val selected = selectedDeviceId != null && selectedDeviceId == device.endpointId
            Column(
                modifier = Modifier.width(78.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                DeviceTile(
                    label = device.name.take(1).uppercase(),
                    selected = selected,
                    borderColor = grouped.brand,
                    borderWidth = if (selected) 1.6.dp else 0.75.dp,
                    background = grouped.brandSoft,
                    onClick = { onPick(device) }
                )
                Text(
                    text = device.name,
                    style = MaterialTheme.typography.labelSmall,
                    color = grouped.onPill,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
        }
    }
}

/** One round device tile. A selected tile gets a circular laser trace around it. */
@Composable
private fun DeviceTile(
    label: String,
    selected: Boolean,
    borderColor: Color,
    borderWidth: androidx.compose.ui.unit.Dp,
    background: Color,
    onClick: () -> Unit
) {
    val grouped = LocalGroupedColors.current
    Box(
        modifier = Modifier.size(70.dp),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(62.dp)
                .clip(CircleShape)
                .background(background)
                .border(borderWidth, borderColor.copy(alpha = if (selected) 0.8f else 0.5f), CircleShape)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = grouped.brand
            )
        }
        if (selected) {
            LaserRing(modifier = Modifier.size(70.dp))
        }
    }
}

/**
 * A sweep arc with a bright cyan head and a fading cobalt/cyan tail. It runs strictly
 * around one selected tile and stops when the tile is deselected. Reduce motion shows a
 * still ring instead of the sweep.
 */
@Composable
private fun LaserRing(modifier: Modifier = Modifier) {
    val reduceMotion by AppPreferences.reduceMotion.collectAsState()
    val spin by rememberInfiniteTransition(label = "laser").animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1100, easing = LinearEasing)),
        label = "laser-spin"
    )
    Canvas(modifier = modifier) {
        val radius = size.minDimension / 2f - 2.dp.toPx()
        val center = Offset(size.width / 2f, size.height / 2f)
        val angle = if (reduceMotion) 0f else spin
        if (reduceMotion) {
            drawCircle(
                color = LaserCyan.copy(alpha = 0.55f),
                radius = radius,
                center = center,
                style = Stroke(width = 2.dp.toPx())
            )
            return@Canvas
        }
        rotateCanvas(degrees = angle, pivot = center) {
            val brush = Brush.sweepGradient(
                colors = listOf(
                    Color.Transparent,
                    LaserCobalt.copy(alpha = 0.05f),
                    LaserCobalt.copy(alpha = 0.35f),
                    LaserCyan.copy(alpha = 0.85f),
                    Color.White.copy(alpha = 0.95f)
                ),
                center = center
            )
            drawArc(
                brush = brush,
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset(center.x - radius, center.y - radius),
                size = androidx.compose.ui.geometry.Size(radius * 2f, radius * 2f),
                style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round)
            )
            // Bright leading head at the sweep seam (3 o'clock in local space).
            drawCircle(
                color = Color.White.copy(alpha = 0.95f),
                radius = 2.2.dp.toPx(),
                center = Offset(center.x + radius, center.y)
            )
            drawCircle(
                color = LaserCyan.copy(alpha = 0.45f),
                radius = 4.6.dp.toPx(),
                center = Offset(center.x + radius, center.y)
            )
        }
    }
}

/** Small searching arc. No expanding radar rings or sonar pulses. */
@Composable
private fun SearchingSpinner(active: Boolean) {
    val grouped = LocalGroupedColors.current
    val reduceMotion by AppPreferences.reduceMotion.collectAsState()
    val angle by rememberInfiniteTransition(label = "search").animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1400, easing = LinearEasing)),
        label = "search-angle"
    )

    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(grouped.brandSoft),
        contentAlignment = Alignment.Center
    ) {
        Canvas(
            modifier = Modifier
                .size(22.dp)
                .rotate(if (active && !reduceMotion) angle else 0f)
        ) {
            drawArc(
                color = grouped.brand,
                startAngle = -90f,
                sweepAngle = if (active) 120f else 360f,
                useCenter = false,
                style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round)
            )
        }
    }
}
