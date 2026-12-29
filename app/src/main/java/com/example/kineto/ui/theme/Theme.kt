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
 * Flat grouped geometry: 16–20 dp card corners, 12 dp controls and full pills for
 * toggles and tiny status marks.
 */
val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(20.dp)
)

/** Fully rounded shape for pills and status capsules. */
val PillShape: Shape = CircleShape

/**
 * True when the app is drawing its dark palette, from the phone's setting or from
 * the three-way theme choice in Settings. Drawing code uses this instead of asking
 * the system, so the choice also reaches the transfer animations.
 */
val LocalAppDark = staticCompositionLocalOf { true }

/**
 * Kineto theme: black and white, light or dark, with one copper accent and status
 * colours only for done, failed and waiting. [LocalGroupedColors] exposes the tokens
 * to every screen.
 */
@Composable
fun KinetoTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    // The palette must look the same on every phone and on the PC page, so the
    // wallpaper palette never wins.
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
        LocalGroupedColors provides groupedColors(darkTheme)
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = AppTypography,
            shapes = AppShapes,
            content = content
        )
    }
}
