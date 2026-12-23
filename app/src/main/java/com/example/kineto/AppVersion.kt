package com.example.kineto

/**
 * Single source of truth for the version shown in the UI.
 *
 * [name] comes from [BuildConfig.VERSION_NAME]. Gradle derives that value from the latest
 * git tag (for example tag `v1.3.0` becomes `1.3.0`) or from `-PkinetoVersionName`, and a
 * new tag updates every screen at once. Do not hardcode a version string in UI code.
 *
 * [label] adds the leading `v` once, so the header and Settings always match the tag.
 */
object AppVersion {
    val name: String = BuildConfig.VERSION_NAME
    val label: String = "v$name"
}
