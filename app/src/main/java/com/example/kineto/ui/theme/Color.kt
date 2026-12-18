package com.example.kineto.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

// ------------------------------------------------------------------ OLED monochrome

/**
 * Kineto palette: true OLED black canvas, Apple iOS dark-mode grouped surfaces, one
 * white ink for actions and strict monochrome greys for everything else.
 *
 * Old token names stay so untouched code keeps compiling; every value is monochrome.
 */

/** True OLED black: the page canvas. */
val MidnightNavy = Color(0xFF000000)

/** Grouped card surface on the black canvas. */
val NavySurface = Color(0xFF111111)

/** Raised surface for inputs, tracks, chips and hairline rows. */
val NavyAccent = Color(0xFF1C1C1E)

/** Monochrome secondary ink (legacy name kept for callers). */
val CobaltBlue = Color(0xFF8E8E93)

/** The single primary action colour: pure white. */
val CobaltHover = Color(0xFFFFFFFF)

/** Primary text and marks. */
val IceWhite = Color(0xFFFFFFFF)

/** iOS secondary label grey. */
val CoolSlate = Color(0xFF8E8E93)

/** Hairline divider. */
val SubtleBorder = Color(0xFF2C2C2E)

/** Neutral highlights. */
val OrigamiLight = Color(0xFFFFFFFF)
val OrigamiMid = Color(0xFF2C2C2E)

/** Completion ink, kept monochrome. */
val FoldTeal = Color(0xFFFFFFFF)

/** Ink used on top of the white primary pill. */
val AccentInk = Color(0xFF000000)

// ---------------------------------------------------------------- app tokens

/** OLED page canvas. */
val OledBlack = Color(0xFF000000)

/** Grouped surface. */
val AppleSurface = Color(0xFF111111)

/** Raised grouped surface: inputs, chips, pressed rows. */
val AppleSurfaceRaised = Color(0xFF1C1C1E)

/** 0.5 dp divider. */
val AppleHairline = Color(0xFF2C2C2E)

/** Secondary label grey. */
val AppleSecondary = Color(0xFF8E8E93)

// ---------------------------------------------------------------- schemes

/**
 * Both schemes are the same OLED monochrome palette: the app always reads as Apple
 * dark mode, so the old navy and cyan can never leak back.
 */
private val MonochromeDark = darkColorScheme(
    primary = CobaltHover,
    onPrimary = AccentInk,
    primaryContainer = AppleSurfaceRaised,
    onPrimaryContainer = IceWhite,
    secondary = AppleSecondary,
    onSecondary = AccentInk,
    secondaryContainer = AppleSurfaceRaised,
    onSecondaryContainer = IceWhite,
    tertiary = IceWhite,
    onTertiary = AccentInk,
    tertiaryContainer = AppleSurfaceRaised,
    onTertiaryContainer = IceWhite,
    background = OledBlack,
    onBackground = IceWhite,
    surface = AppleSurface,
    onSurface = IceWhite,
    surfaceVariant = AppleSurfaceRaised,
    onSurfaceVariant = CoolSlate,
    outline = AppleHairline,
    outlineVariant = AppleHairline,
    error = Color(0xFFFFFFFF),
    onError = Color(0xFF000000),
    errorContainer = AppleSurfaceRaised,
    onErrorContainer = Color(0xFFFFFFFF),
    scrim = Color(0xFF000000)
)

val KinetoDarkColorScheme = MonochromeDark

val KinetoLightColorScheme = lightColorScheme(
    primary = AccentInk,
    onPrimary = IceWhite,
    primaryContainer = Color(0xFFE5E5EA),
    onPrimaryContainer = AccentInk,
    secondary = AccentInk,
    onSecondary = IceWhite,
    secondaryContainer = Color(0xFFE5E5EA),
    onSecondaryContainer = AccentInk,
    tertiary = AccentInk,
    onTertiary = IceWhite,
    tertiaryContainer = Color(0xFFE5E5EA),
    onTertiaryContainer = AccentInk,
    background = Color(0xFFF2F2F7),
    onBackground = AccentInk,
    surface = Color(0xFFFFFFFF),
    onSurface = AccentInk,
    surfaceVariant = Color(0xFFE5E5EA),
    onSurfaceVariant = Color(0xFF6C6C70),
    outline = Color(0xFFC7C7CC),
    outlineVariant = Color(0xFFD1D1D6),
    error = Color(0xFF000000),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFE5E5EA),
    onErrorContainer = Color(0xFF000000),
    scrim = Color(0xFF000000)
)

// ---------------------------------------------------------------- transfer glow

/**
 * Accents for the transfer animation. Strictly monochrome: white wave on charcoal.
 */
data class TransferGlowColors(
    val wave: Color,
    val waveSecondary: Color,
    val success: Color,
    val shockwave: Color,
    val capsuleScrim: Color
)

private val DarkGlow = TransferGlowColors(
    wave = Color(0xFFFFFFFF),
    waveSecondary = Color(0xFF8E8E93),
    success = Color(0xFFFFFFFF),
    shockwave = Color(0xFFFFFFFF).copy(alpha = 0.35f),
    capsuleScrim = Color(0xF21C1C1E)
)

private val LightGlow = DarkGlow

internal fun transferGlowColors(darkTheme: Boolean): TransferGlowColors =
    if (darkTheme) DarkGlow else LightGlow

val LocalTransferGlowColors = staticCompositionLocalOf { DarkGlow }

// ---------------------------------------------------------------- grouped surfaces

/**
 * Tonal grouped surfaces: OLED black page, #111111 cards, #1C1C1E raised tone, 0.5 dp
 * hairline and a single white ink for primary actions.
 */
data class GroupedColors(
    val page: Color,
    val card: Color,
    val cardSoft: Color,
    val hairline: Color,
    val brand: Color,
    val brandSoft: Color,
    val success: Color,
    val warning: Color,
    val pill: Color,
    val onPill: Color
)

private fun monochromeGrouped(): GroupedColors = GroupedColors(
    page = OledBlack,
    card = AppleSurface,
    cardSoft = AppleSurfaceRaised,
    hairline = AppleHairline,
    brand = Color(0xFFFFFFFF),
    brandSoft = Color(0xFFFFFFFF).copy(alpha = 0.12f),
    success = Color(0xFFFFFFFF),
    warning = AppleSecondary,
    pill = AppleSurfaceRaised,
    onPill = AppleSecondary
)

internal fun groupedColors(
    surface: Color,
    outlineVariant: Color,
    primary: Color,
    darkTheme: Boolean
): GroupedColors = monochromeGrouped()

val LocalGroupedColors = staticCompositionLocalOf {
    monochromeGrouped()
}
