package com.example.kineto.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize

/**
 * One motion vocabulary for the whole product: Apple-style rubber springs.
 *
 * - Press feedback: quick squash, springy overshoot back.
 * - Collapsible panels: medium-bouncy spring on size.
 * - Pills and light toggles: low-bouncy spring for a playful pop.
 * - The web page mirrors the same feel with `--spring: cubic-bezier(.34,1.56,.64,1)`.
 */
object AppMotion {

    const val FAST_MS = 120
    const val NORMAL_MS = 220
    const val SLOW_MS = 320

    /** Decelerating glide used for enter/exit translation (legacy callers). */
    val glide = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

    /** Apple spring: medium bounce, medium-low stiffness. The default for panels. */
    val bouncy: SpringSpec<Float> = spring(
        dampingRatio = Spring.DampingRatioMediumBouncy,
        stiffness = Spring.StiffnessMediumLow
    )

    /** Rubber toggle/chip spring: low bouncy, playful overshoot. */
    val bouncyLow: SpringSpec<Float> = spring(
        dampingRatio = Spring.DampingRatioLowBouncy,
        stiffness = Spring.StiffnessMediumLow
    )

    /** Press squash + spring back on buttons, tiles and toggles. */
    val press: SpringSpec<Float> = spring(
        dampingRatio = Spring.DampingRatioMediumBouncy,
        stiffness = 700f
    )

    /** Size spring for animateContentSize on collapsible panels. */
    val bouncySize: FiniteAnimationSpec<IntSize> = spring(
        dampingRatio = Spring.DampingRatioMediumBouncy,
        stiffness = Spring.StiffnessMediumLow
    )

    /** Offset spring for pop-in / slide transitions. */
    val bouncyOffset: FiniteAnimationSpec<IntOffset> = spring(
        dampingRatio = Spring.DampingRatioMediumBouncy,
        stiffness = Spring.StiffnessMediumLow
    )

    /** Colour spring for tabs, switches and chips. */
    val bouncyColor: SpringSpec<Color> = spring(
        dampingRatio = Spring.DampingRatioMediumBouncy,
        stiffness = Spring.StiffnessMediumLow
    )

    /** Dp spring for growing rails and rings. */
    val bouncyDp: SpringSpec<Dp> = spring(
        dampingRatio = Spring.DampingRatioMediumBouncy,
        stiffness = Spring.StiffnessMediumLow
    )

    /** Calm settle for cards and sheets; a touch of overshoot. */
    val settle: SpringSpec<Float> = spring(dampingRatio = 0.72f, stiffness = 380f)

    /** Eager pop for confirmations (checkmarks, badges, TransferPill). */
    val pop: SpringSpec<Float> = spring(dampingRatio = 0.5f, stiffness = 560f)
}
