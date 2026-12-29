package com.example.kineto.prefs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsDefaultsTest {

    @Test
    fun defaultProtocolIsHttp() {
        assertFalse(DEFAULT_USE_HTTPS)
    }

    @Test
    fun firstTimeHttpWarningShowsOnceThenStaysHidden() {
        assertTrue(shouldShowHttpWarning(useHttps = false, warningSeen = false))
        // After the user dismisses it, the warning stays hidden.
        assertFalse(shouldShowHttpWarning(useHttps = false, warningSeen = true))
        // HTTPS never shows the warning.
        assertFalse(shouldShowHttpWarning(useHttps = true, warningSeen = false))
        assertFalse(shouldShowHttpWarning(useHttps = true, warningSeen = true))
        assertEquals(
            "Files and your PIN travel without encryption. Use this on your home Wi-Fi or with a USB cable.",
            HTTP_WARNING_TEXT
        )
    }

    @Test
    fun themePreferenceSavesAndLoadsAllThreeChoices() {
        assertEquals(ThemeMode.SYSTEM, ThemeMode.Default)
        ThemeMode.values().forEach { mode ->
            assertEquals(mode, ThemeMode.fromWire(mode.wire))
        }
        assertEquals("system", ThemeMode.SYSTEM.wire)
        assertEquals("light", ThemeMode.LIGHT.wire)
        assertEquals("dark", ThemeMode.DARK.wire)
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromWire(null))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromWire("unknown"))
    }

    @Test
    fun themeChoiceResolvesAgainstTheSystemSetting() {
        assertFalse(resolveDarkTheme(ThemeMode.SYSTEM, systemDark = false))
        assertTrue(resolveDarkTheme(ThemeMode.SYSTEM, systemDark = true))
        assertFalse(resolveDarkTheme(ThemeMode.LIGHT, systemDark = true))
        assertTrue(resolveDarkTheme(ThemeMode.DARK, systemDark = false))
    }
}
