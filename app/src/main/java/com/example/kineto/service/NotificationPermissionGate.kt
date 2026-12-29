package com.example.kineto.service

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Tracks whether a server start happened without POST_NOTIFICATIONS so the in-app UI can
 * surface a banner instead of silently missing foreground/transfer notifications.
 * Manual starts still use the rationale dialog; auto-starts (tile, USB receiver, wired
 * link) cannot show a dialog, so they flag this state for the next visible screen.
 */
object NotificationPermissionGate {

    private val _needsBanner = MutableStateFlow(false)
    val needsBanner: StateFlow<Boolean> = _needsBanner.asStateFlow()

    fun hasPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context.applicationContext,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    /** Called by every server start path; flags the banner only when permission is missing. */
    fun noteServerStart(context: Context) {
        _needsBanner.value = !hasPermission(context)
    }

    fun clear() {
        _needsBanner.value = false
    }
}
