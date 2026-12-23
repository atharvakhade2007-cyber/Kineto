package com.example.kineto.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.kineto.ui.theme.AppMotion
import com.example.kineto.ui.theme.LocalGroupedColors

/** 0.5 dp hairline divider between grouped rows. */
@Composable
fun Hairline(modifier: Modifier = Modifier, startIndent: Dp = 0.dp) {
    val grouped = LocalGroupedColors.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = startIndent)
            .height(0.5.dp)
            .background(grouped.hairline)
    )
}

/**
 * Rubber press feedback: squashes slightly while pressed, then springs back with a
 * small overshoot. Pass the same [interactionSource] to `clickable`.
 */
@Composable
fun Modifier.pressBounce(
    interactionSource: InteractionSource,
    pressedScale: Float = 0.94f
): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = AppMotion.press,
        label = "press-bounce"
    )
    return this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/**
 * Monochrome iOS-style switch: white track when on, charcoal track when off.
 *
 * Only GPU-composited properties move: the thumb uses a graphicsLayer translation
 * driven by animateDpAsState, and the track/thumb/border colours use animateColorAsState.
 * Size, padding and layout weights stay fixed, so the parent row never re-measures during
 * the transition. Rapid taps inside the 220 ms settle window are ignored.
 */
@Composable
fun MonoSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val grouped = LocalGroupedColors.current
    val active = enabled && onCheckedChange != null
    val currentCallback by rememberUpdatedState(onCheckedChange)
    var lastToggleAt by remember { mutableStateOf(0L) }

    val trackColor by animateColorAsState(
        targetValue = if (checked) Color.White else grouped.cardSoft,
        animationSpec = tween(durationMillis = 180),
        label = "mono-switch-track"
    )
    val borderColor by animateColorAsState(
        targetValue = if (checked) Color.Transparent else Color(0xFF48484A),
        animationSpec = tween(durationMillis = 180),
        label = "mono-switch-border"
    )
    val thumbColor by animateColorAsState(
        targetValue = when {
            !enabled -> Color(0xFF636366)
            checked -> Color.Black
            else -> grouped.onPill
        },
        animationSpec = tween(durationMillis = 180),
        label = "mono-switch-thumb"
    )
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 20.dp else 0.dp,
        animationSpec = tween(durationMillis = 180),
        label = "mono-switch-offset"
    )
    val interaction = remember { MutableInteractionSource() }

    Box(
        modifier = modifier
            .size(width = 46.dp, height = 28.dp)
            .clip(CircleShape)
            .background(if (enabled) trackColor else Color(0xFF2C2C2E))
            .border(1.dp, borderColor, CircleShape)
            .toggleable(
                value = checked,
                enabled = active,
                role = Role.Switch,
                interactionSource = interaction,
                indication = null,
                onValueChange = { next ->
                    val now = System.currentTimeMillis()
                    if (now - lastToggleAt < 220L) return@toggleable
                    lastToggleAt = now
                    currentCallback?.invoke(next)
                }
            )
            .padding(3.dp)
    ) {
        Box(
            modifier = Modifier
                .size(20.dp)
                .graphicsLayer { translationX = thumbOffset.toPx() }
                .background(thumbColor, CircleShape)
        )
    }
}

/** Inverted white pill: the one primary action on a screen. */
@Composable
fun PillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tonal: Boolean = false,
    compact: Boolean = false
) {
    val grouped = LocalGroupedColors.current
    val interaction = remember { MutableInteractionSource() }
    Button(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interaction,
        shape = CircleShape,
        contentPadding = PaddingValues(
            horizontal = if (compact) 16.dp else 22.dp,
            vertical = if (compact) 8.dp else 12.dp
        ),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (tonal) grouped.cardSoft else Color.White,
            contentColor = if (tonal) Color.White else Color.Black,
            disabledContainerColor = if (tonal) grouped.cardSoft else Color(0xFF2C2C2E),
            disabledContentColor = grouped.onPill
        ),
        modifier = modifier.pressBounce(interaction, pressedScale = 0.96f)
    ) {
        Text(text = text, style = MaterialTheme.typography.labelLarge)
    }
}

/** Quiet tonal pill: secondary actions on grouped surfaces. */
@Composable
fun TonalPill(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    compact: Boolean = true
) {
    val grouped = LocalGroupedColors.current
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(grouped.cardSoft)
            .pressBounce(interaction, pressedScale = 0.95f)
            .clickable(
                enabled = enabled,
                interactionSource = interaction,
                indication = null,
                onClick = onClick
            )
            .padding(
                horizontal = if (compact) 16.dp else 22.dp,
                vertical = if (compact) 9.dp else 12.dp
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = if (enabled) Color.White else grouped.onPill
        )
    }
}

/** Small quiet text action used inside grouped rows. */
@Composable
fun RowAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    danger: Boolean = false
) {
    val grouped = LocalGroupedColors.current
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .clip(CircleShape)
            .pressBounce(interaction, pressedScale = 0.92f)
            .clickable(
                enabled = enabled,
                interactionSource = interaction,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = when {
                !enabled -> grouped.onPill
                danger -> Color(0xFFFFFFFF)
                else -> Color(0xFFFFFFFF)
            }
        )
    }
}

/** Status dot: white when active, grey when idle. */
@Composable
fun StatusDot(active: Boolean, modifier: Modifier = Modifier, size: Dp = 8.dp) {
    val grouped = LocalGroupedColors.current
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(if (active) Color.White else grouped.onPill)
    )
}

/** A grouped Apple section: #111111 rounded block, optional eyebrow header above it. */
@Composable
fun GroupSection(
    title: String? = null,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit
) {
    androidx.compose.foundation.layout.Column(modifier = modifier.fillMaxWidth()) {
        if (title != null) {
            if (action == null) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelSmall,
                    color = LocalGroupedColors.current.onPill,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
                )
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.labelSmall,
                        color = LocalGroupedColors.current.onPill,
                        modifier = Modifier.weight(1f)
                    )
                    action()
                }
            }
        }
        GroupedSurface(modifier = Modifier.fillMaxWidth()) {
            androidx.compose.foundation.layout.Column(
                modifier = Modifier.fillMaxWidth()
            ) {
                content()
            }
        }
    }
}

/** Standard row padding inside a grouped card. */
val AppleRowPadding = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)

/** Icon-only round action button with rubber press feedback. */
@Composable
fun CircleIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .clip(CircleShape)
            .pressBounce(interaction, pressedScale = 0.88f)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

/** Row with a title on the left and an action/value on the right. */
@Composable
fun AppleRow(
    modifier: Modifier = Modifier,
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}
