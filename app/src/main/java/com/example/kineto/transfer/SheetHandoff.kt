package com.example.kineto.transfer

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.dp
import com.example.kineto.ui.theme.DarkInk
import kotlin.math.PI
import kotlin.math.sin

/**
 * The hand-off: one paper sheet with sharp edges and a folded corner.
 *
 * Sender: the sheet lifts, tilts and slides off the top edge, leaving a hairline trail.
 * Receiver: the sheet drops in from the top edge, slows, overshoots a little, settles and
 * then fades into the card.
 *
 * No blur and no glow: the shape, the fold and the movement carry the idea.
 */
fun DrawScope.drawSheetHandoff(
    clock: Float,
    progress: Float,
    accent: Color,
    ink: Color,
    outgoing: Boolean,
    completed: Boolean,
    completedAt: Float,
    reduceMotion: Boolean,
    alpha: Float = 1f
) {
    if (alpha <= 0.01f) return

    val sheetWidth = size.minDimension * 0.54f
    val sheetHeight = sheetWidth * 1.2f
    val center = Offset(size.width / 2f, size.height / 2f)

    if (reduceMotion) {
        drawSheet(center, sheetWidth, sheetHeight, 0f, 1f, accent, ink, alpha)
        return
    }

    val lift = smooth((clock / 0.38f).coerceIn(0f, 1f))
    val fly = smooth(((clock - 0.38f) / 0.69f).coerceIn(0f, 1f))
    val arrive = smooth((clock / 0.62f).coerceIn(0f, 1f))
    val settleOut = smooth(((clock - 0.78f) / 0.32f).coerceIn(0f, 1f))

    val scale: Float
    val rotation: Float
    val offsetY: Float
    val sheetAlpha: Float

    if (outgoing) {
        scale = 1f + 0.06f * lift
        rotation = -8f * lift
        offsetY = -fly * (center.y + sheetHeight)
        sheetAlpha = 1f - fly
    } else {
        scale = 1f
        rotation = -6f * (1f - arrive) + 2.5f * sin(arrive * PI.toFloat())
        offsetY = -(1f - arrive) * (center.y + sheetHeight)
        sheetAlpha = arrive * (1f - settleOut)
    }

    if (sheetAlpha <= 0.02f) return

    // Earlier files leave a small stack behind the active sheet.
    val stack = (progress * 3f).toInt().coerceIn(0, 3)
    for (index in stack downTo 1) {
        val shift = index * 7.dp.toPx()
        drawSheet(
            center = Offset(center.x - shift, center.y - shift * 0.55f),
            width = sheetWidth,
            height = sheetHeight,
            rotation = -2.2f * index,
            scale = 1f,
            accent = accent,
            ink = ink,
            alpha = 0.45f * sheetAlpha * alpha
        )
    }

    if (outgoing && fly > 0.01f) {
        val tail = center.y + offsetY + sheetHeight / 2f
        drawLine(
            brush = Brush.verticalGradient(
                listOf(accent.copy(alpha = 0f), accent.copy(alpha = 0.45f * sheetAlpha * alpha))
            ),
            start = Offset(center.x, center.y),
            end = Offset(center.x, tail),
            strokeWidth = 1.dp.toPx()
        )
    }

    val drop = if (completed) 4.dp.toPx() else 0f
    drawSheet(
        center = Offset(center.x, center.y + offsetY + drop),
        width = sheetWidth,
        height = sheetHeight,
        rotation = rotation,
        scale = scale,
        accent = accent,
        ink = ink,
        alpha = sheetAlpha * alpha
    )

    if (completed && completedAt >= 0f) {
        val sweep = ((clock - completedAt) / 0.5f).coerceIn(0f, 1f)
        val top = center.y + offsetY + drop - sheetHeight / 2f
        val y = top + sheetHeight * sweep
        drawLine(
            color = accent.copy(alpha = (1f - sweep) * 0.7f * alpha),
            start = Offset(center.x - sheetWidth / 2f, y),
            end = Offset(center.x + sheetWidth / 2f, y),
            strokeWidth = 1.2.dp.toPx()
        )
    }
}

private fun DrawScope.drawSheet(
    center: Offset,
    width: Float,
    height: Float,
    rotation: Float,
    scale: Float,
    accent: Color,
    ink: Color,
    alpha: Float
) {
    if (alpha <= 0.01f) return

    withTransform({
        rotate(rotation, center)
        scale(scale, scale, center)
    }) {
        val left = center.x - width / 2f
        val top = center.y - height / 2f
        val right = left + width
        val bottom = top + height
        val corner = 9.dp.toPx()
        val fold = width * 0.24f

        val body = Path().apply {
            moveTo(left + corner, top)
            lineTo(right - fold, top)
            lineTo(right, top + fold)
            lineTo(right, bottom - corner)
            quadraticBezierTo(right, bottom, right - corner, bottom)
            lineTo(left + corner, bottom)
            quadraticBezierTo(left, bottom, left, bottom - corner)
            lineTo(left, top + corner)
            quadraticBezierTo(left, top, left + corner, top)
            close()
        }
        drawPath(body, DarkInk.copy(alpha = 0.94f * alpha))
        drawPath(body, accent.copy(alpha = 0.55f * alpha), style = Stroke(1.dp.toPx()))

        val folded = Path().apply {
            moveTo(right - fold, top)
            lineTo(right, top + fold)
            lineTo(right - fold, top + fold)
            close()
        }
        drawPath(folded, accent.copy(alpha = 0.20f * alpha))

        // A small block and three rules: the sheet reads as a page, not a blank card.
        val pad = width * 0.14f
        drawRoundRect(
            color = accent.copy(alpha = 0.30f * alpha),
            topLeft = Offset(left + pad, top + pad),
            size = Size(width * 0.30f, width * 0.22f),
            cornerRadius = CornerRadius(2.dp.toPx())
        )
        val ruleHeight = 1.6.dp.toPx()
        val gap = height * 0.075f
        var y = top + height * 0.52f
        val fractions = floatArrayOf(0.72f, 0.62f, 0.44f)
        fractions.forEach { fraction ->
            drawRoundRect(
                color = ink.copy(alpha = 0.42f * alpha),
                topLeft = Offset(left + pad, y),
                size = Size(width * fraction, ruleHeight),
                cornerRadius = CornerRadius(ruleHeight / 2f)
            )
            y += gap
        }
    }
}

private fun smooth(value: Float): Float = value * value * (3f - 2f * value)
