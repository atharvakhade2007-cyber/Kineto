package com.example.kineto.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.spring

/**
 * One motion vocabulary for the whole product.
 *
 * Durations follow the iOS rhythm (180 / 320 / 520 ms) and the curves are Apple's
 * "Implicit" glide plus a springy settle, mirrored in the web page as
 * `--ease: cubic-bezier(.22,1,.36,1)`.
 */
object AppMotion {

    const val FAST_MS = 180
    const val NORMAL_MS = 320
    const val SLOW_MS = 520

    /** Decelerating glide used for every enter/exit translation. */
    val glide = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

    /** Overlapping settle for cards and sheets. */
    val settle = spring<Float>(dampingRatio = 0.72f, stiffness = 380f)

    /** Eager pop for confirmations (checkmarks, badges). */
    val pop = spring<Float>(dampingRatio = 0.5f, stiffness = 620f)
}
