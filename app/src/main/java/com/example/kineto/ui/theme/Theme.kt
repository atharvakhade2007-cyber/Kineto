package com.example.kineto.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/**
 * Apple-style geometry: continuous-feeling rounded grouped cards (22 dp), 16 dp
 * controls and full pills for toggles and tiny status marks.
 */
val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

/** Fully rounded shape for pills and status capsules. */
val PillShape: Shape = CircleShape

/**
 * True when the app is drawing its dark palette, either from the phone's setting or from
 * the "Dark theme" switch. Drawing code uses this instead of asking the system, so the
 * switch also reaches the transfer animations.
 */
val LocalAppDark = staticCompositionLocalOf { true }

/**
 * OLED monochrome theme. Both dark and light paths resolve to the same Apple dark
 * monochrome palette, so the app always reads as black canvas, #111111 cards and white
 * ink. [LocalGroupedColors] exposes the tonal grouped surfaces to every screen.
 */
@Composable
fun KinetoTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    // The OLED monochrome identity must look the same on every phone and on the PC page,
    // so the wallpaper palette never wins.
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)

        else -> KinetoDarkColorScheme
    }

    CompositionLocalProvider(
        LocalAppDark provides true,
        LocalTransferGlowColors provides transferGlowColors(true),
        LocalGroupedColors provides groupedColors(
            surface = colorScheme.surface,
            outlineVariant = colorScheme.outlineVariant,
            primary = colorScheme.primary,
            darkTheme = true
        )
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = AppTypography,
            shapes = AppShapes,
            content = content
        )
    }
}
