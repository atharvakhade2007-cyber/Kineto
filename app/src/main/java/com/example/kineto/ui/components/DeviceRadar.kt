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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.kineto.nearby.NearbyTransferManager
import com.example.kineto.network.LanPeer
import com.example.kineto.prefs.AppPreferences
import com.example.kineto.ui.theme.LocalGroupedColors

/**
 * Nearby receivers as bubbles, the AirDrop way: tap the phone you want to send to.
 */
@Composable
fun DeviceRadar(
    devices: List<NearbyTransferManager.Device>,
    searching: Boolean,
    onPick: (NearbyTransferManager.Device) -> Unit,
    modifier: Modifier = Modifier,
    peers: List<LanPeer> = emptyList(),
    onPickPeer: (LanPeer) -> Unit = {}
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
            Column(
                modifier = Modifier.width(78.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .size(62.dp)
                        .clip(CircleShape)
                        .background(grouped.brandSoft)
                        .border(1.dp, grouped.brand.copy(alpha = 0.55f), CircleShape)
                        .clickable { onPickPeer(peer) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = peer.name.take(1).uppercase(),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = grouped.brand
                    )
                }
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
            Column(
                modifier = Modifier.width(78.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .size(62.dp)
                        .clip(CircleShape)
                        .background(grouped.brandSoft)
                        .border(0.75.dp, grouped.brand.copy(alpha = 0.35f), CircleShape)
                        .clickable { onPick(device) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = device.name.take(1).uppercase(),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = grouped.brand
                    )
                }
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

@Composable
private fun SearchingSpinner(active: Boolean) {
    val grouped = LocalGroupedColors.current
    val reduceMotion by AppPreferences.reduceMotion.collectAsState()
    val angle by rememberInfiniteTransition(label = "radar").animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1400, easing = LinearEasing)),
        label = "radar-angle"
    )
    // The wavefront: two rings leave the dot and fade, like a sonar ping.
    val wave by rememberInfiniteTransition(label = "radar-wave").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1900, easing = LinearEasing)),
        label = "wavefront"
    )
    val pinging = active && !reduceMotion

    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(grouped.brandSoft),
        contentAlignment = Alignment.Center
    ) {
        if (pinging) {
            Canvas(Modifier.size(40.dp)) {
                val center = Offset(size.width / 2f, size.height / 2f)
                for (index in 0 until 2) {
                    val phase = (wave + index * 0.5f) % 1f
                    drawCircle(
                        color = grouped.brand.copy(alpha = (1f - phase) * 0.45f),
                        radius = size.minDimension * (0.22f + 0.30f * phase),
                        center = center,
                        style = Stroke(width = 1.4.dp.toPx())
                    )
                }
            }
        }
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
