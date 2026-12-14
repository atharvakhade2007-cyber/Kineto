package com.example.kineto.transfer

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.spring

/**
 * Timings for the sheet hand-off.
 *
 * The full-screen stage is short on purpose: the sheet leaves, then the app is usable again
 * and only the small pill stays on screen.
 */
object AirDropStyle {

    /** Time for the receiver's card to fade and grow into place. */
    const val ENTER_SECONDS = 0.30f

    /** How long the finished card stays before it leaves. */
    const val HOLD_SECONDS = 0.8f

    /** Fade duration after the hold. */
    const val EXIT_SECONDS = 0.30f

    /** Breathing period, kept for callers that still ask for it. */
    const val BREATH_SECONDS = 1.6f

    /** How long the full-screen stage lasts before it becomes a pill. */
    const val FULL_STAGE_SECONDS = 1.1f

    /** Cross-fade between the full stage and the pill. */
    const val PILL_FADE_SECONDS = 0.25f

    /** How long the finished pill stays before it fades out. */
    const val PILL_HOLD_SECONDS = 1.2f

    /** How far the sender's card shrinks as it fades into the screen. */
    const val SHRINK_FRACTION = 0.88f

    /** Starting scale for the receiver's card before it grows in. */
    const val ARRIVE_SCALE = 0.82f

    /** Decelerating glide (Apple's implicit curve). */
    val glide = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

    /** Landing settle: slight overshoot, then rest. */
    val settle = spring<Float>(dampingRatio = 0.72f, stiffness = 380f)

    /** Sheet landing: a little more overshoot than the card settle. */
    val land = spring<Float>(dampingRatio = 0.62f, stiffness = 420f)

    /** Checkmark / badge pop. */
    val pop = spring<Float>(dampingRatio = 0.5f, stiffness = 620f)
}
