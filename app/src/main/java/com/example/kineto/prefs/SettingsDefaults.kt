package com.example.kineto.prefs

/** The PC link uses plain HTTP by default. HTTPS is opt-in in Settings. */
const val DEFAULT_USE_HTTPS = false

/** Plain HTTP warning copy shown once on the phone. */
const val HTTP_WARNING_TEXT =
    "Files and your PIN travel without encryption. Use this on your home Wi-Fi or with a USB cable."

/** Three-way theme choice saved in preferences. */
enum class ThemeMode(val wire: String) {
    SYSTEM("system"),
    LIGHT("light"),
    DARK("dark");

    companion object {
        val Default: ThemeMode = SYSTEM

        fun fromWire(raw: String?): ThemeMode =
            values().firstOrNull { it.wire == raw } ?: Default
    }
}

/** Resolves the saved theme choice against the phone's current setting. */
fun resolveDarkTheme(mode: ThemeMode, systemDark: Boolean): Boolean = when (mode) {
    ThemeMode.SYSTEM -> systemDark
    ThemeMode.LIGHT -> false
    ThemeMode.DARK -> true
}

/** True only the first time HTTP is active, until the warning is dismissed. */
fun shouldShowHttpWarning(useHttps: Boolean, warningSeen: Boolean): Boolean =
    !useHttps && !warningSeen
