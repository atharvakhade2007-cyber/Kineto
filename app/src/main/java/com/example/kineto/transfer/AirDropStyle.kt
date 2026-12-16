package com.example.kineto.transfer

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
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

    // ------------------------------------------------------------ NFC portal warp

    /** Total one-shot Portal Warp slingshot duration, then the portal canvas leaves. */
    const val PORTAL_TOTAL_MS = 1200

    /** Stage 1: the top portal slit opens. */
    const val PORTAL_OPEN_MS = 250

    /** Stage 2: files launch into (sender) or emerge from (receiver) the slit. */
    const val PORTAL_FLIGHT_MS = 600

    /** Stage 3: the portal flashes and snaps shut. */
    const val PORTAL_COLLAPSE_MS = 350

    /** Width of the glowing slit at full open. */
    const val PORTAL_SLIT_MAX_DP = 220f

    /** Delay before the second haptic, when files cross the portal. */
    const val PORTAL_HAPTIC_CLICK_MS = 450L

    /** The confirmation pill starts as the portal closes. */
    const val PORTAL_PILL_START_MS = 1050L

    /** The confirmation pill stays for exactly one second. */
    const val PORTAL_PILL_HOLD_MS = 1000L

    /** Upward slide + fade-out after the one-second hold. */
    const val PORTAL_PILL_EXIT_MS = 200L

    /** Stage 1 and Stage 3 curve: quick open, clean stop. */
    val portalOpen = FastOutSlowInEasing

    /** Stage 2 sender launch: accelerate up into the slit. */
    val portalLaunch = CubicBezierEasing(0.4f, 0.0f, 0.2f, 1.0f)

    /** Stage 2 receiver emergence: crisp spring settle into the screen centre. */
    val portalEmerge = spring<Float>(
        dampingRatio = 0.72f,
        stiffness = Spring.StiffnessMediumLow
    )
}
