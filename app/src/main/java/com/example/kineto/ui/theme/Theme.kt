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
 * Apple's geometry with Android's reach: 22 dp grouped cards, 14 dp controls and a pill
 * for anything that toggles or confirms.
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
 * Adaptive hybrid theme.
 *
 * [darkTheme] comes from the caller: the "Dark theme" switch, or the phone's own setting
 * when the switch is off. On top of the Material scheme, [LocalGroupedColors] adds the
 * iOS-style grouped surfaces (tinted page, inset cards, hairlines) so both languages share
 * one palette.
 */
@Composable
fun KinetoTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    // The midnight navy and cobalt identity must look the same on every phone and on
    // the PC page, so the wallpaper palette never wins. Material components still
    // style everything.
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)

        darkTheme -> KinetoDarkColorScheme
        else -> KinetoLightColorScheme
    }

    CompositionLocalProvider(
        LocalAppDark provides darkTheme,
        LocalTransferGlowColors provides transferGlowColors(darkTheme),
        LocalGroupedColors provides groupedColors(
            surface = colorScheme.surface,
            outlineVariant = colorScheme.outlineVariant,
            primary = colorScheme.primary,
            darkTheme = darkTheme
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
