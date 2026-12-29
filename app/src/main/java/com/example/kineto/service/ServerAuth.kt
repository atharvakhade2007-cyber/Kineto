package com.example.kineto.service

import android.content.Context
import android.util.Base64
import android.util.Log
import com.example.kineto.prefs.AppPreferences
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * Session tokens for the PC browser workspace.
 *
 * Every token is 32 random bytes. Only its SHA-256 hash is kept, in memory for
 * short-lived modes and in AppPreferences for the remembered "Trusted device" mode.
 * Three pairing modes exist:
 *  - trusted: remembered device, long-lived cookie, listed in Trusted devices.
 *  - pin:     PIN every time, browser-session cookie only, never persisted.
 *  - guest:   quick unlock, short TTL (default 15 min), expires on its own.
 */
object ServerAuth {

    const val MODE_TRUSTED = "trusted"
    const val MODE_PIN = "pin"
    const val MODE_GUEST = "guest"
    const val COOKIE_NAME = "kineto_session"
    const val HEADER_NAME = "X-Kineto-Token"

    private const val TAG = "ServerAuth"
    private const val TOKEN_BYTES = 32
    private const val MIN_TOKEN_LENGTH = 32
    private const val PIN_SESSION_TTL_MS = 12L * 60 * 60 * 1000
    private const val TRUSTED_TTL_MS = 30L * 24 * 60 * 60 * 1000

    data class Session(
        val tokenHash: String,
        val clientId: String,
        val clientName: String,
        val mode: String,
        val createdAt: Long,
        val expiresAt: Long,
        val clipboardSync: Boolean = true
    ) {
        val expired: Boolean
            get() = expiresAt <= System.currentTimeMillis()
    }

    private val sessions = ConcurrentHashMap<String, Session>()
    private val random = SecureRandom()

    fun isValidMode(mode: String): Boolean =
        mode == MODE_TRUSTED || mode == MODE_PIN || mode == MODE_GUEST

    /** Issues a new token and returns it with its stored session. */
    fun issue(
        context: Context,
        clientId: String,
        clientName: String,
        requestedMode: String,
        clipboardSync: Boolean = true
    ): Pair<String, Session>? {
        AppPreferences.ensureLoaded(context)
        val mode = if (isValidMode(requestedMode)) {
            requestedMode
        } else {
            AppPreferences.PC_MODE_PIN
        }
        val now = System.currentTimeMillis()
        val ttl = when (mode) {
            MODE_TRUSTED -> TRUSTED_TTL_MS
            MODE_GUEST -> AppPreferences.guestTtlMinutesFor(context).coerceIn(1, 120) * 60_000L
            else -> PIN_SESSION_TTL_MS
        }
        val token = newToken()
            ?: return null
        val session = Session(
            tokenHash = hash(token),
            clientId = clientId.trim().take(128),
            clientName = clientName.trim().take(40),
            mode = mode,
            createdAt = now,
            expiresAt = now + ttl,
            clipboardSync = clipboardSync
        )
        sessions[session.tokenHash] = session
        if (mode == MODE_TRUSTED && session.clientId.isNotEmpty()) {
            AppPreferences.trustDevice(
                context,
                session.clientId,
                session.clientName,
                AppPreferences.DEVICE_KIND_PC
            )
            AppPreferences.addTrustedToken(
                context,
                session.tokenHash,
                session.clientId,
                session.clientName,
                session.expiresAt,
                clipboardSync
            )
        }
        pruneExpired(now)
        return token to session
    }

    /** True when [token] maps to a live session. */
    fun validate(context: Context, token: String): Session? {
        val value = token.trim()
        if (value.length < MIN_TOKEN_LENGTH) return null
        AppPreferences.ensureLoaded(context)
        val tokenHash = hash(value)
        val now = System.currentTimeMillis()
        var session = sessions[tokenHash]
        if (session == null) {
            session = AppPreferences.trustedTokens(context)
                .firstOrNull { it.tokenHash == tokenHash }
                ?.let { stored ->
                    Session(
                        tokenHash = stored.tokenHash,
                        clientId = stored.clientId,
                        clientName = stored.name,
                        mode = MODE_TRUSTED,
                        createdAt = stored.expiresAt - TRUSTED_TTL_MS,
                        expiresAt = stored.expiresAt,
                        clipboardSync = stored.clipboardSync
                    )
                }
            if (session != null) sessions[tokenHash] = session
        }
        if (session == null) return null
        if (session.expiresAt <= now) {
            sessions.remove(tokenHash)
            if (session.mode == MODE_TRUSTED) {
                AppPreferences.removeTrustedToken(context, tokenHash)
            }
            return null
        }
        // Removing a trusted device deletes its stored token. Do not keep serving the
        // in-memory copy after that revocation.
        if (session.mode == MODE_TRUSTED) {
            val stored = AppPreferences.trustedTokens(context).map { it.tokenHash }.toSet()
            if (!isTrustedTokenStillStored(session, stored)) {
                sessions.remove(tokenHash)
                return null
            }
        }
        return session
    }

    /**
     * Revokes exactly one session token, used by the browser's Lock/Logout action.
     * Returns true when a live token was removed.
     */
    fun revokeToken(context: Context, token: String): Boolean {
        val value = token.trim()
        if (value.length < MIN_TOKEN_LENGTH) return false
        AppPreferences.ensureLoaded(context)
        val tokenHash = hash(value)
        val existing = sessions.remove(tokenHash)
        var removedDisk = false
        if (existing?.mode == MODE_TRUSTED ||
            AppPreferences.trustedTokens(context).any { it.tokenHash == tokenHash }
        ) {
            AppPreferences.removeTrustedToken(context, tokenHash)
            removedDisk = true
        }
        return existing != null || removedDisk
    }

    /** Explicit header wins over cookie, which wins over query fallback. */
    fun pickToken(header: String?, cookie: String?, query: String?): String =
        header?.trim()?.takeIf { it.isNotEmpty() }
            ?: cookie?.trim()?.takeIf { it.isNotEmpty() }
            ?: query?.trim().orEmpty()

    /** Pure revocation helper, covered by unit tests. */
    internal fun removeSessionsForClient(
        sessions: MutableMap<String, Session>,
        clientId: String
    ): Int {
        val id = clientId.trim()
        if (id.isEmpty()) return 0
        val before = sessions.size
        sessions.entries.removeAll { it.value.clientId == id }
        return before - sessions.size
    }

    /** A remembered trusted session is valid only while its token is still stored. */
    internal fun isTrustedTokenStillStored(session: Session, storedHashes: Set<String>): Boolean =
        session.mode != MODE_TRUSTED || session.tokenHash in storedHashes

    /** Cleans stored trust tokens and drops in-memory ones that no longer exist. */
    fun pruneStored(context: Context) {
        AppPreferences.ensureLoaded(context)
        AppPreferences.pruneTrustedTokens(context)
        val storedHashes = AppPreferences.trustedTokens(context).map { it.tokenHash }.toSet()
        val removed = sessions.entries.removeAll { entry ->
            entry.value.mode == MODE_TRUSTED && entry.key !in storedHashes
        }
        if (removed) Log.d(TAG, "Dropped stale trusted browser sessions")
    }

    /** Revokes every token, in memory and on disk. */
    fun revokeAll(context: Context) {
        sessions.clear()
        AppPreferences.clearTrustedTokens(context)
        Log.d(TAG, "Revoked all browser sessions")
    }

    /** Revokes every non-remembered token; called when the server stops. */
    fun revokeEphemeral() {
        sessions.entries.removeAll { it.value.mode != MODE_TRUSTED }
    }

    /** Revokes only short-lived guest tokens. */
    fun revokeGuests() {
        val before = sessions.size
        sessions.entries.removeAll { it.value.mode == MODE_GUEST }
        Log.d(TAG, "Revoked ${before - sessions.size} guest sessions")
    }

    /** Drops tokens for one device id, used when a trusted device is removed. */
    fun revokeClient(context: Context, clientId: String) {
        val id = clientId.trim()
        if (id.isEmpty()) return
        removeSessionsForClient(sessions, id)
        AppPreferences.removeTrustedTokensForClient(context, id)
    }

    fun activeCount(): Int = sessions.values.count { !it.expired }

    fun activeGuestCount(): Int = sessions.values.count { !it.expired && it.mode == MODE_GUEST }

    private fun pruneExpired(now: Long) {
        sessions.entries.removeAll { it.value.expiresAt <= now }
    }

    private fun newToken(): String? = try {
        val bytes = ByteArray(TOKEN_BYTES)
        random.nextBytes(bytes)
        Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    } catch (e: Exception) {
        Log.e(TAG, "Could not create a session token", e)
        null
    }

    private fun hash(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { String.format("%02x", it) }
    }
}
