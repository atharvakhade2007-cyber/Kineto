package com.example.kineto.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

// ---------------------------------------------------------------- brand palette

/**
 * The Kineto palette, taken from the origami paper-plane logo. The launcher icon, the
 * app windows, every screen and the PC page use these same values.
 */

/** Deep midnight navy: the page, the launcher icon and the browser page. */
val MidnightNavy = Color(0xFF0A1128)

/** Elevated navy for cards, sheets and containers. */
val NavySurface = Color(0xFF111C3D)

/** Royal navy for secondary containers, hover states and the icon glow. */
val NavyAccent = Color(0xFF172854)

/** Electric cobalt: the primary action colour and the PIN badge. */
val CobaltBlue = Color(0xFF2563EB)

/** Lighter cobalt for hover, waves, focus rings and progress. */
val CobaltHover = Color(0xFF3B82F6)

/** Crisp ice white: primary text and the foreground mark. */
val IceWhite = Color(0xFFFFFFFF)

/** Cool slate for secondary text. */
val CoolSlate = Color(0xFF94A3B8)

/** Subtle border between stacked navy surfaces. */
val SubtleBorder = Color(0xFF1E293B)

/** Origami fold highlights, used for soft tints. */
val OrigamiLight = Color(0xFFE2E8F0)
val OrigamiMid = Color(0xFFCBD5E1)

/** Completion accent, kept apart from the brand blue so "done" reads as done. */
val FoldTeal = Color(0xFF2DD4BF)

// ---------------------------------------------------------------- light page

val PaperBackground = Color(0xFFF8FAFC)
val PaperSurface = Color(0xFFFFFFFF)
val PaperContainer = Color(0xFFE2E8F0)
val PaperInk = Color(0xFF0A1128)
val PaperMuted = Color(0xFF475569)

// ---------------------------------------------------------------- schemes

/**
 * Default scheme. Midnight navy page, elevated navy cards, cobalt actions, ice white
 * text and slate secondary text, exactly as the logo reads.
 */
val KinetoDarkColorScheme = darkColorScheme(
    primary = CobaltHover,
    onPrimary = IceWhite,
    primaryContainer = NavyAccent,
    onPrimaryContainer = IceWhite,
    secondary = CobaltBlue,
    onSecondary = IceWhite,
    secondaryContainer = NavyAccent,
    onSecondaryContainer = OrigamiLight,
    tertiary = FoldTeal,
    onTertiary = Color(0xFF04121C),
    tertiaryContainer = Color(0xFF0F3B3A),
    onTertiaryContainer = Color(0xFFB8F5EC),
    background = MidnightNavy,
    onBackground = IceWhite,
    surface = NavySurface,
    onSurface = IceWhite,
    surfaceVariant = NavyAccent,
    onSurfaceVariant = CoolSlate,
    outline = SubtleBorder,
    outlineVariant = SubtleBorder,
    error = Color(0xFFF87171),
    onError = Color(0xFF330000),
    errorContainer = Color(0xFF41100E),
    onErrorContainer = Color(0xFFFFDAD6),
    scrim = Color(0xFF000000)
)

/** Light scheme for phones that stay in light mode: paper page, navy ink. */
val KinetoLightColorScheme = lightColorScheme(
    primary = NavyAccent,
    onPrimary = IceWhite,
    primaryContainer = PaperContainer,
    onPrimaryContainer = PaperInk,
    secondary = CobaltBlue,
    onSecondary = IceWhite,
    secondaryContainer = PaperContainer,
    onSecondaryContainer = PaperInk,
    tertiary = Color(0xFF0F766E),
    onTertiary = IceWhite,
    tertiaryContainer = Color(0xFFCFF7F0),
    onTertiaryContainer = Color(0xFF00201B),
    background = PaperBackground,
    onBackground = PaperInk,
    surface = PaperSurface,
    onSurface = PaperInk,
    surfaceVariant = PaperContainer,
    onSurfaceVariant = PaperMuted,
    outline = OrigamiMid,
    outlineVariant = PaperContainer,
    error = Color(0xFFB3261E),
    onError = IceWhite,
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    scrim = Color(0xFF000000)
)

// ---------------------------------------------------------------- transfer glow

/**
 * Accents for the transfer animation. They never follow a wallpaper, so the origami
 * fold always reads as cobalt light on navy.
 */
data class TransferGlowColors(
    val wave: Color,
    val waveSecondary: Color,
    val success: Color,
    val shockwave: Color,
    val capsuleScrim: Color
)

private val DarkGlow = TransferGlowColors(
    wave = CobaltHover,
    waveSecondary = CobaltBlue,
    success = FoldTeal,
    shockwave = CobaltHover.copy(alpha = 0.55f),
    capsuleScrim = Color(0xF2111C3D)
)

private val LightGlow = TransferGlowColors(
    wave = CobaltBlue,
    waveSecondary = NavyAccent,
    success = Color(0xFF0F766E),
    shockwave = CobaltBlue.copy(alpha = 0.35f),
    capsuleScrim = Color(0xF7FFFFFF)
)

internal fun transferGlowColors(darkTheme: Boolean): TransferGlowColors =
    if (darkTheme) DarkGlow else LightGlow

val LocalTransferGlowColors = staticCompositionLocalOf { DarkGlow }

// ---------------------------------------------------------------- grouped surfaces

/**
 * Grouped-list surfaces on top of the Material colour roles: a navy page, inset cards,
 * hairline separators and a cobalt accent. Values follow the active scheme, so the
 * grouped look and the Material components never drift apart.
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

internal fun groupedColors(
    surface: Color,
    outlineVariant: Color,
    primary: Color,
    darkTheme: Boolean
): GroupedColors = if (darkTheme) {
    GroupedColors(
        page = MidnightNavy,
        card = surface,
        cardSoft = NavyAccent,
        hairline = SubtleBorder,
        brand = primary,
        brandSoft = primary.copy(alpha = 0.20f),
        success = FoldTeal,
        warning = OrigamiLight,
        pill = NavyAccent,
        onPill = CoolSlate
    )
} else {
    GroupedColors(
        page = PaperBackground,
        card = surface,
        cardSoft = PaperContainer,
        hairline = outlineVariant,
        brand = NavyAccent,
        brandSoft = NavyAccent.copy(alpha = 0.10f),
        success = Color(0xFF0F766E),
        warning = PaperMuted,
        pill = PaperContainer,
        onPill = PaperMuted
    )
}

val LocalGroupedColors = staticCompositionLocalOf {
    groupedColors(NavySurface, SubtleBorder, CobaltHover, true)
}
