package com.example.kineto.privacy

import android.content.Context
import com.example.kineto.clipboard.ClipboardHandoff
import com.example.kineto.nearby.NearbyFileStore
import com.example.kineto.nearby.NearbyTransferManager
import com.example.kineto.prefs.AppPreferences
import com.example.kineto.repository.HistoryStore
import com.example.kineto.repository.PlaybackStore
import com.example.kineto.repository.TransferQueueRepository
import com.example.kineto.service.ServerAuth
import com.example.kineto.ui.components.clearThumbCache
import com.example.kineto.widget.KinetoWidgetProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * One place for the two privacy states of the app:
 *  - Incognito mode wipes old history/recent/clipboard data and stops new persistence.
 *  - Session lock revokes browser sessions, rotates the PIN and hides widget details.
 */
object PrivacyControls {

    private const val PRIVACY_PREFS = "kineto_privacy"
    private const val KEY_SESSION_LOCKED = "session_locked"

    private val _sessionLocked = MutableStateFlow(false)
    val sessionLocked: StateFlow<Boolean> = _sessionLocked.asStateFlow()

    @Volatile
    private var incognitoCleanupDone = false

    @Volatile
    private var lockStateLoaded = false

    private fun privacyPrefs(context: Context) =
        context.applicationContext.getSharedPreferences(PRIVACY_PREFS, Context.MODE_PRIVATE)

    /** Restores the lock flag after process death, so widget redaction cannot drop out. */
    fun isSessionLocked(context: Context): Boolean {
        if (!lockStateLoaded) {
            _sessionLocked.value = privacyPrefs(context).getBoolean(KEY_SESSION_LOCKED, false)
            lockStateLoaded = true
        }
        return _sessionLocked.value
    }

    /** Smooth toggle entry point used by Settings and the header eye. */
    fun setIncognitoMode(context: Context, enabled: Boolean) {
        val app = context.applicationContext
        AppPreferences.ensureLoaded(app)
        val was = AppPreferences.incognitoMode.value
        AppPreferences.setIncognitoMode(app, enabled)
        if (enabled && !was) wipeForIncognito(app)
        if (!enabled) incognitoCleanupDone = false
        KinetoWidgetProvider.requestUpdate(app, immediate = true)
    }

    /**
     * If the app starts while Incognito is already on, remove any leftover persisted
     * history once per process. Active rows stay in memory, but never return to disk.
     */
    fun ensureIncognitoCleanup(context: Context) {
        val app = context.applicationContext
        AppPreferences.ensureLoaded(app)
        if (!AppPreferences.incognitoMode.value) {
            incognitoCleanupDone = false
            return
        }
        if (incognitoCleanupDone) return
        incognitoCleanupDone = true
        wipeForIncognito(app)
    }

    /** Removes all existing history, recent items, cache and clipboard entries. */
    private fun wipeForIncognito(context: Context) {
        HistoryStore.clear(context)
        NearbyTransferManager.clearRecent(context)
        ClipboardHandoff.clearForIncognito(context)
        PlaybackStore.clear(context)
        NearbyFileStore.clearIndex(context)
        clearThumbCache()
        AppPreferences.forgetRecentPeers(context)
        AppPreferences.clearScratchpad(context)
        TransferQueueRepository.purgePersistedAndFinished(context)
        KinetoWidgetProvider.requestUpdate(context, immediate = true)
    }

    /** Immediate lock: no prompt, no activity. Old browser tokens stop working at once. */
    fun lockSession(context: Context) {
        val app = context.applicationContext
        lockStateLoaded = true
        _sessionLocked.value = true
        privacyPrefs(app).edit().putBoolean(KEY_SESSION_LOCKED, true).apply()
        TransferQueueRepository.regeneratePin()
        ServerAuth.revokeAll(app)
        ClipboardHandoff.clearForIncognito(app)
        KinetoWidgetProvider.requestUpdate(app, immediate = true)
    }

    /** Opening the app unlocks the widget privacy state. */
    fun unlockSession(context: Context) {
        val app = context.applicationContext
        if (!isSessionLocked(app)) return
        lockStateLoaded = true
        _sessionLocked.value = false
        privacyPrefs(app).edit().putBoolean(KEY_SESSION_LOCKED, false).apply()
        KinetoWidgetProvider.requestUpdate(app, immediate = true)
    }
}
