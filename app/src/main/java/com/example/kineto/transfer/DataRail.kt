package com.example.kineto.transfer

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.dp
import kotlin.random.Random

/**
 * The progress rail: a strip of ticks that scrolls past a fixed read-head, like a receipt
 * going through a reader. Flat, sharp and free of glow, so it reads as a machine detail
 * instead of decoration.
 *
 * The sender's strip runs right to left (bytes leaving), the receiver's runs left to right
 * (bytes arriving). Ticks already past the head are solid, the rest are faint, so progress
 * is visible at a glance and the scroll rate follows the real speed.
 */
private val TickHeights: FloatArray = run {
    val random = Random(97)
    FloatArray(64) { random.nextFloat() }
}

@Composable
fun DataRail(
    progress: Float,
    outgoing: Boolean,
    accent: Color,
    completed: Boolean,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier
) {
    Canvas(modifier) {
        drawDataRail(progress, outgoing, accent, completed, reduceMotion)
    }
}

fun DrawScope.drawDataRail(
    progress: Float,
    outgoing: Boolean,
    accent: Color,
    completed: Boolean,
    reduceMotion: Boolean
) {
    val tickWidth = 2.dp.toPx()
    val step = tickWidth + 3.dp.toPx()
    val count = (size.width / step).toInt().coerceAtLeast(1)
    val headX = size.width * 0.5f
    val width = size.width
    val scroll = if (reduceMotion) 0f else progress * count * step
    val direction = if (outgoing) -1f else 1f

    for (index in 0 until count) {
        val raw = index * step + direction * scroll
        val x = ((raw % width) + width) % width
        val height = size.height * (0.5f + 0.5f * TickHeights[index % TickHeights.size])
        val passed = completed || if (outgoing) x < headX else x > headX
        drawRect(
            color = accent.copy(alpha = if (passed) 0.92f else 0.12f),
            topLeft = Offset(x, size.height - height),
            size = Size(tickWidth, height)
        )
    }

    if (!completed) {
        drawLine(
            color = accent.copy(alpha = 0.85f),
            start = Offset(headX, 0f),
            end = Offset(headX, size.height),
            strokeWidth = 1.5.dp.toPx()
        )
        drawCircle(accent, radius = 2.2.dp.toPx(), center = Offset(headX, 1.5.dp.toPx()))
    }
}
