package com.example.kineto.transfer

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

/**
 * The room behind the hand-off: one flat scrim, and the paper sheet on top of it.
 *
 * There are no drifting colour clouds, no grain and no glow. The scrim only exists for the
 * short full-screen stage, so the app stays readable the moment the sheet has left.
 */
@Composable
fun AmbientBackdrop(
    seconds: Float,
    progress: Float,
    accent: Color,
    ink: Color,
    scrim: Color,
    scrimAlpha: Float,
    outgoing: Boolean,
    completed: Boolean,
    completedAt: Float,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier
) {
    if (scrimAlpha <= 0.001f) return

    Canvas(modifier.fillMaxSize()) {
        drawRect(scrim.copy(alpha = scrim.alpha * scrimAlpha))
        drawSheetHandoff(
            clock = seconds,
            progress = progress,
            accent = accent,
            ink = ink,
            outgoing = outgoing,
            completed = completed,
            completedAt = completedAt,
            reduceMotion = reduceMotion,
            alpha = scrimAlpha
        )
    }
}
