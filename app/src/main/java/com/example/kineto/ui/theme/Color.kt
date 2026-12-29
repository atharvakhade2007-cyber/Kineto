package com.example.kineto.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

// ------------------------------------------------------------------ accent

/** The one accent: primary actions, focus rings and active text. Matches the PC page. */
val CopperAccentDark = Color(0xFFE07A5F)
val CopperAccentLight = Color(0xFFB4532F)
val OnCopperDark = Color(0xFF1A0D08)
val OnCopperLight = Color(0xFFFFFFFF)

// ------------------------------------------------------------------ dark (OLED)

val DarkCanvas = Color(0xFF000000)
val DarkSurface = Color(0xFF0E0E0E)
val DarkRaised = Color(0xFF161616)
val DarkPressed = Color(0xFF1F1F1F)
val DarkHairline = Color(0xFF262626)
val DarkInk = Color(0xFFFFFFFF)
val DarkInkSecondary = Color(0xFFA3A3A3)
val DarkInkMuted = Color(0xFF6B6B6B)

// ------------------------------------------------------------------ light

val LightCanvas = Color(0xFFFFFFFF)
val LightSurface = Color(0xFFF5F5F5)
val LightRaised = Color(0xFFEBEBEB)
val LightPressed = Color(0xFFDEDEDE)
val LightHairline = Color(0xFFE3E3E3)
val LightInk = Color(0xFF000000)
val LightInkSecondary = Color(0xFF5C5C5C)
val LightInkMuted = Color(0xFF9A9A9A)

// ------------------------------------------------------------------ status

val DoneGreenDark = Color(0xFF4ADE80)
val FailedRedDark = Color(0xFFF87171)
val WaitingAmberDark = Color(0xFFFBBF24)
val DoneGreenLight = Color(0xFF15803D)
val FailedRedLight = Color(0xFFB91C1C)
val WaitingAmberLight = Color(0xFFB45309)

// ------------------------------------------------------------------ schemes

private val KinetoDarkScheme = darkColorScheme(
    primary = CopperAccentDark,
    onPrimary = OnCopperDark,
    primaryContainer = DarkRaised,
    onPrimaryContainer = DarkInk,
    secondary = DarkInkSecondary,
    onSecondary = DarkCanvas,
    secondaryContainer = DarkRaised,
    onSecondaryContainer = DarkInk,
    tertiary = CopperAccentDark,
    onTertiary = OnCopperDark,
    tertiaryContainer = DarkRaised,
    onTertiaryContainer = DarkInk,
    background = DarkCanvas,
    onBackground = DarkInk,
    surface = DarkSurface,
    onSurface = DarkInk,
    surfaceVariant = DarkRaised,
    onSurfaceVariant = DarkInkSecondary,
    outline = DarkHairline,
    outlineVariant = DarkHairline,
    error = FailedRedDark,
    onError = DarkCanvas,
    errorContainer = DarkRaised,
    onErrorContainer = FailedRedDark,
    scrim = DarkCanvas
)

private val KinetoLightScheme = lightColorScheme(
    primary = CopperAccentLight,
    onPrimary = OnCopperLight,
    primaryContainer = LightRaised,
    onPrimaryContainer = LightInk,
    secondary = LightInkSecondary,
    onSecondary = LightCanvas,
    secondaryContainer = LightRaised,
    onSecondaryContainer = LightInk,
    tertiary = CopperAccentLight,
    onTertiary = OnCopperLight,
    tertiaryContainer = LightRaised,
    onTertiaryContainer = LightInk,
    background = LightCanvas,
    onBackground = LightInk,
    surface = LightSurface,
    onSurface = LightInk,
    surfaceVariant = LightRaised,
    onSurfaceVariant = LightInkSecondary,
    outline = LightHairline,
    outlineVariant = LightHairline,
    error = FailedRedLight,
    onError = LightCanvas,
    errorContainer = LightRaised,
    onErrorContainer = FailedRedLight,
    scrim = LightCanvas
)

val KinetoDarkColorScheme = KinetoDarkScheme
val KinetoLightColorScheme = KinetoLightScheme

// ---------------------------------------------------------------- transfer glow

/** Colours for the transfer animation, in the same monochrome plus copper system. */
data class TransferGlowColors(
    val wave: Color,
    val waveSecondary: Color,
    val success: Color,
    val shockwave: Color,
    val capsuleScrim: Color
)

private val DarkGlow = TransferGlowColors(
    wave = CopperAccentDark,
    waveSecondary = DarkInkSecondary,
    success = DoneGreenDark,
    shockwave = CopperAccentDark.copy(alpha = 0.35f),
    capsuleScrim = Color(0xF20E0E0E)
)

private val LightGlow = TransferGlowColors(
    wave = CopperAccentLight,
    waveSecondary = LightInkSecondary,
    success = DoneGreenLight,
    shockwave = CopperAccentLight.copy(alpha = 0.28f),
    capsuleScrim = Color(0xF2FFFFFF)
)

internal fun transferGlowColors(darkTheme: Boolean): TransferGlowColors =
    if (darkTheme) DarkGlow else LightGlow

val LocalTransferGlowColors = staticCompositionLocalOf { DarkGlow }

// ---------------------------------------------------------------- grouped surfaces

/**
 * Semantic palette shared by every screen. Both themes come from one token set:
 * canvas, card, raised, pressed, hairline, three ink levels, accent and status.
 */
data class GroupedColors(
    val page: Color,
    val card: Color,
    val cardSoft: Color,
    val pressed: Color,
    val hairline: Color,
    val brand: Color,
    val brandSoft: Color,
    val onBrand: Color,
    val ink: Color,
    val inkSecondary: Color,
    val inkMuted: Color,
    val success: Color,
    val warning: Color,
    val danger: Color,
    val pill: Color,
    val onPill: Color
)

private fun darkGrouped(): GroupedColors = GroupedColors(
    page = DarkCanvas,
    card = DarkSurface,
    cardSoft = DarkRaised,
    pressed = DarkPressed,
    hairline = DarkHairline,
    brand = CopperAccentDark,
    brandSoft = CopperAccentDark.copy(alpha = 0.16f),
    onBrand = OnCopperDark,
    ink = DarkInk,
    inkSecondary = DarkInkSecondary,
    inkMuted = DarkInkMuted,
    success = DoneGreenDark,
    warning = WaitingAmberDark,
    danger = FailedRedDark,
    pill = DarkRaised,
    onPill = DarkInkSecondary
)

private fun lightGrouped(): GroupedColors = GroupedColors(
    page = LightCanvas,
    card = LightSurface,
    cardSoft = LightRaised,
    pressed = LightPressed,
    hairline = LightHairline,
    brand = CopperAccentLight,
    brandSoft = CopperAccentLight.copy(alpha = 0.14f),
    onBrand = OnCopperLight,
    ink = LightInk,
    inkSecondary = LightInkSecondary,
    inkMuted = LightInkMuted,
    success = DoneGreenLight,
    warning = WaitingAmberLight,
    danger = FailedRedLight,
    pill = LightRaised,
    onPill = LightInkSecondary
)

internal fun groupedColors(darkTheme: Boolean): GroupedColors =
    if (darkTheme) darkGrouped() else lightGrouped()

val LocalGroupedColors = staticCompositionLocalOf { darkGrouped() }
