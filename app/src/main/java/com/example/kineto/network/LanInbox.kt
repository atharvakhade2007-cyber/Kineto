package com.example.kineto.network

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.kineto.prefs.AppPreferences
import com.example.kineto.service.KinetoServerService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.net.URLDecoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * The handshake for a Wi-Fi file offer and for a PC browser asking to connect.
 *
 * Unknown devices raise a one-tap trust prompt (Always trust / Accept once / Decline)
 * that closes itself after [TRUST_WINDOW_MS]. Trusted devices skip the prompt: the
 * persistent phone `instanceId` and the PC browser's localStorage `kineto_client_id`
 * are stored in [AppPreferences.trustDevice].
 *
 * The receiver socket is the embedded Ktor server in [KinetoServerService]. It binds to
 * [LISTEN_HOST] (0.0.0.0) so every Wi-Fi / hotspot interface can reach it, and the port
 * it actually listens on is exposed here as [activePort]. Discovery beacons, QR codes
 * and NFC handshakes all read the same port.
 */
object LanInbox {

    const val LISTEN_HOST = "0.0.0.0"
    const val DEFAULT_PORT = 8080

    /** Prompt kinds, stored alongside each trusted device. */
    const val KIND_PHONE = AppPreferences.DEVICE_KIND_PHONE
    const val KIND_PC = AppPreferences.DEVICE_KIND_PC

    /** How long an unanswered one-tap trust prompt stays up. */
    const val TRUST_WINDOW_MS = 60_000L

    private const val TAG = "LanInbox"

    /** Percent-encoded traversal or null-byte markers that must never reach a path. */
    private val ENCODED_PATH_TRICK = Regex("(?i)(%2e|%2f|%5c|%00)")

    /**
     * True when [raw] is a safe single file name: no path separators, no "..",
     * no encoded traversal and no absolute/drive path prefix.
     */
    fun isSafeIncomingName(raw: String): Boolean {
        val value = raw.trim()
        if (value.isEmpty() || value.length > 255) return false
        if (value.contains('\u0000')) return false
        if (ENCODED_PATH_TRICK.containsMatchIn(value)) return false
        val decoded = runCatching { URLDecoder.decode(value, "UTF-8") }.getOrNull() ?: return false
        if (decoded.contains('\u0000')) return false
        if (decoded.contains('/') || decoded.contains('\\')) return false
        if (decoded == "." || decoded == "..") return false
        if (Regex("^[A-Za-z]:").containsMatchIn(decoded)) return false
        if (value.startsWith("/") || value.startsWith("\\")) return false
        return true
    }

    /**
     * Resolves [rawRelative] inside [inboxRoot] and proves the normalized result stays
     * under the root. Returns null for "../", encoded traversal or absolute paths.
     */
    fun safeResolveInInbox(inboxRoot: File, rawRelative: String): File? {
        val value = rawRelative.trim()
        if (value.isEmpty() || value.length > 512) return null
        if (value.contains('\u0000') || ENCODED_PATH_TRICK.containsMatchIn(value)) return null
        val decoded = runCatching { URLDecoder.decode(value, "UTF-8") }.getOrNull() ?: return null
        if (decoded.contains('\u0000') || decoded.startsWith("/") || decoded.startsWith("\\")) {
            return null
        }
        val segments = decoded.split('/', '\\')
        if (segments.any { it == ".." || it.isEmpty() || it == "." }) return null
        val candidate = File(inboxRoot, decoded)
        if (candidate.isAbsolute) return null
        return try {
            val rootPath = inboxRoot.toPath().toAbsolutePath().normalize()
            val targetPath = candidate.toPath().toAbsolutePath().normalize()
            if (targetPath != rootPath && targetPath.startsWith(rootPath)) candidate else null
        } catch (e: Exception) {
            null
        }
    }

    /** One-tap answers on the trust prompt. */
    enum class TrustChoice { ALWAYS, ONCE, DECLINE }

    /** The port the receiver server is listening on right now. */
    @Volatile
    var activePort: Int = DEFAULT_PORT
        private set

    private val _activePort = MutableStateFlow(DEFAULT_PORT)
    val activePortFlow: StateFlow<Int> = _activePort.asStateFlow()

    /** True after the embedded server reports that it is listening. */
    @Volatile
    var serverListening: Boolean = false
        private set

    data class Offer(
        val id: String,
        val deviceName: String,
        val fileCount: Int,
        val totalBytes: Long,
        val at: Long,
        val deviceId: String = ""
    )

    /**
     * A device waiting for the user's one-tap answer. [kind] is [KIND_PHONE] for a
     * Wi-Fi file offer or [KIND_PC] for a PC browser that wants to open the page.
     */
    data class TrustPrompt(
        val id: String,
        val deviceId: String,
        val deviceName: String,
        val kind: String,
        val fileCount: Int = 0,
        val totalBytes: Long = 0L,
        val at: Long,
        val expiresAt: Long
    )

    private const val OFFER_LIFETIME_MS = 120_000L

    private val _trustPrompt = MutableStateFlow<TrustPrompt?>(null)
    val trustPrompt: StateFlow<TrustPrompt?> = _trustPrompt.asStateFlow()

    private val promptLock = Any()

    /** Pending prompts in arrival order; only the first is shown. */
    private val pendingPrompts = LinkedHashMap<String, TrustPrompt>()

    private val answers = ConcurrentHashMap<String, Boolean>()
    private val askedAt = ConcurrentHashMap<String, Long>()

    /** Called by [KinetoServerService] once its socket is bound on [LISTEN_HOST]. */
    fun noteServerStarted(port: Int = DEFAULT_PORT) {
        activePort = port
        _activePort.value = port
        serverListening = true
        Log.d(TAG, "Receiver server listening on $LISTEN_HOST:$port")
    }

    /** Called when the server stops, so callers know the socket is gone. */
    fun noteServerStopped() {
        serverListening = false
        synchronized(promptLock) {
            val iterator = pendingPrompts.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                askedAt.putIfAbsent(entry.key, entry.value.at)
                answers[entry.key] = false
            }
            _trustPrompt.value = pendingPrompts.values.firstOrNull()
        }
    }

    /**
     * Makes sure the receiver server on 0.0.0.0 is starting. Used while Phone
     * visibility is on, and while My QR or NFC Tap is active.
     */
    fun ensureServer(context: Context) {
        val app = context.applicationContext
        runCatching {
            ContextCompat.startForegroundService(
                app,
                Intent(app, KinetoServerService::class.java)
                    .setAction(KinetoServerService.ACTION_START)
            )
        }.onFailure { Log.w(TAG, "Could not start receiver server", it) }
    }

    fun propose(offer: Offer) {
        askedAt[offer.id] = offer.at
        val now = System.currentTimeMillis()
        val prompt = TrustPrompt(
            id = offer.id,
            deviceId = offer.deviceId,
            deviceName = offer.deviceName.ifBlank { "Nearby phone" },
            kind = KIND_PHONE,
            fileCount = offer.fileCount,
            totalBytes = offer.totalBytes,
            at = now,
            expiresAt = now + TRUST_WINDOW_MS
        )
        synchronized(promptLock) {
            pendingPrompts[prompt.id] = prompt
            syncPromptLocked()
        }
    }

    /** Answers a phone offer (kept for callers that only accept or reject). */
    fun decide(id: String, accepted: Boolean) {
        // An offer that was auto-accepted never went through propose(), so it still
        // needs a timestamp or decision() would treat it as unknown.
        askedAt.putIfAbsent(id, System.currentTimeMillis())
        answers[id] = accepted
        synchronized(promptLock) {
            pendingPrompts.remove(id)
            _trustPrompt.value = pendingPrompts.values.firstOrNull()
        }
    }

    /**
     * Applies the user's one-tap answer to a prompt. For a phone offer this also records
     * the accept/reject decision the sender is polling for; for a PC browser it updates
     * the trust/once/declined state the page is polling for.
     */
    fun answerTrust(context: Context, id: String, choice: TrustChoice) {
        val prompt = synchronized(promptLock) {
            val found = pendingPrompts.remove(id) ?: return
            if (found.expiresAt <= System.currentTimeMillis()) {
                expirePromptLocked(found)
                syncPromptLocked()
                return
            }
            _trustPrompt.value = pendingPrompts.values.firstOrNull()
            found
        }
        val app = context.applicationContext
        val accepted = choice != TrustChoice.DECLINE
        if (choice == TrustChoice.ALWAYS) {
            if (prompt.deviceId.isNotBlank()) {
                AppPreferences.trustDevice(app, prompt.deviceId, prompt.deviceName, KIND_PHONE)
            } else {
                // An older sender has no instanceId; keep the old name-based trust.
                AppPreferences.trustPeer(app, prompt.deviceName)
            }
        }
        decide(prompt.id, accepted)
    }

    /** True when this PC browser id is in the Trusted devices list. */
    fun isClientTrusted(context: Context, clientId: String): Boolean {
        val id = clientId.trim()
        if (id.isEmpty()) return false
        return AppPreferences.isTrustedDevice(context, id)
    }

    /** Drops prompts whose 60-second window ran out. */
    fun expireStale() {
        synchronized(promptLock) { syncPromptLocked() }
        val now = System.currentTimeMillis()
        for (id in askedAt.keys.toList()) {
            val asked = askedAt[id] ?: continue
            if (now - asked > OFFER_LIFETIME_MS) forget(id)
        }
    }

    fun decision(id: String): Boolean? {
        val asked = askedAt[id] ?: return null
        if (System.currentTimeMillis() - asked > OFFER_LIFETIME_MS) {
            forget(id)
            return false
        }
        return answers[id]
    }

    fun forget(id: String) {
        answers.remove(id)
        askedAt.remove(id)
        synchronized(promptLock) {
            pendingPrompts.remove(id)
            _trustPrompt.value = pendingPrompts.values.firstOrNull()
        }
    }

    /** Drops offers nobody answered, so a stuck dialog cannot block the next send. */
    fun clearStale() {
        expireStale()
    }

    // ------------------------------------------------------------------ prompts

    /** Expires prompts and publishes the first live one. Caller holds [promptLock]. */
    private fun syncPromptLocked() {
        val now = System.currentTimeMillis()
        val expired = ArrayList<TrustPrompt>()
        val iterator = pendingPrompts.values.iterator()
        while (iterator.hasNext()) {
            val prompt = iterator.next()
            if (prompt.expiresAt <= now) {
                iterator.remove()
                expired.add(prompt)
            }
        }
        expired.forEach { expirePromptLocked(it) }
        _trustPrompt.value = pendingPrompts.values.firstOrNull()
    }

    private fun synchronizePrompts() {
        synchronized(promptLock) { syncPromptLocked() }
    }

    /** A prompt that timed out counts as a decline. Caller holds [promptLock]. */
    private fun expirePromptLocked(prompt: TrustPrompt) {
        askedAt.putIfAbsent(prompt.id, prompt.at)
        answers[prompt.id] = false
    }
}
