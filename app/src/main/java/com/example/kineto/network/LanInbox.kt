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

    /** "Accept once" lasts for this browser/server session. */
    private const val ONCE_TTL_MS = 12L * 60 * 60 * 1000

    private const val TAG = "LanInbox"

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

    /** PC client ids allowed for this session by "Accept once". */
    private val onceApproved = ConcurrentHashMap<String, Long>()

    /** PC client ids the user declined; only an explicit retry clears this. */
    private val declinedPcs = ConcurrentHashMap<String, Long>()

    /** PC client id -> prompt id currently shown on the phone. */
    private val pcPromptByClient = ConcurrentHashMap<String, String>()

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
        // A stopped server cannot serve a session, so one-time approvals are gone too.
        onceApproved.clear()
        declinedPcs.clear()
        synchronized(promptLock) {
            val iterator = pendingPrompts.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.value.kind == KIND_PC) {
                    iterator.remove()
                } else {
                    askedAt.putIfAbsent(entry.key, entry.value.at)
                    answers[entry.key] = false
                }
            }
            pcPromptByClient.clear()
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
        if (prompt.kind == KIND_PC) {
            val clientId = prompt.deviceId
            when (choice) {
                TrustChoice.ALWAYS -> {
                    AppPreferences.trustDevice(app, clientId, prompt.deviceName, KIND_PC)
                    onceApproved.remove(clientId)
                    declinedPcs.remove(clientId)
                }
                TrustChoice.ONCE -> {
                    onceApproved[clientId] = System.currentTimeMillis() + ONCE_TTL_MS
                    declinedPcs.remove(clientId)
                }
                TrustChoice.DECLINE -> {
                    declinedPcs[clientId] = System.currentTimeMillis()
                }
            }
            pcPromptByClient.remove(clientId)
            return
        }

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

    /**
     * Called by the PC trust-status route. Returns "trusted", "pending", "declined" or
     * "unknown". An unknown client gets a 60-second prompt on the phone.
     */
    fun pcTrustState(context: Context, clientId: String, clientName: String): String {
        val id = clientId.trim().take(128)
        if (id.isEmpty()) return "unknown"
        synchronizePrompts()
        if (AppPreferences.isTrustedDevice(context, id)) return "trusted"
        val onceUntil = onceApproved[id] ?: 0L
        if (onceUntil > System.currentTimeMillis()) return "trusted"
        if (onceUntil > 0L && onceUntil <= System.currentTimeMillis()) onceApproved.remove(id)

        synchronized(promptLock) {
            val existingId = pcPromptByClient[id]
            if (existingId != null && pendingPrompts.containsKey(existingId)) return "pending"
            if (declinedPcs.containsKey(id)) return "declined"

            val now = System.currentTimeMillis()
            val prompt = TrustPrompt(
                id = "pc-" + UUID.randomUUID(),
                deviceId = id,
                deviceName = clientName.trim().take(40).ifBlank { "PC browser" },
                kind = KIND_PC,
                at = now,
                expiresAt = now + TRUST_WINDOW_MS
            )
            pendingPrompts[prompt.id] = prompt
            pcPromptByClient[id] = prompt.id
            _trustPrompt.value = pendingPrompts.values.firstOrNull()
        }
        return "pending"
    }

    /** Clears a previous decline and raises a fresh prompt for this PC browser. */
    fun requestPcTrust(context: Context, clientId: String, clientName: String): String {
        val id = clientId.trim().take(128)
        if (id.isEmpty()) return "unknown"
        declinedPcs.remove(id)
        synchronized(promptLock) {
            pcPromptByClient.remove(id)?.let { pendingPrompts.remove(it) }
            syncPromptLocked()
        }
        return pcTrustState(context, id, clientName)
    }

    /** True when this PC client id is trusted already (Always trust or Accept once). */
    fun isClientTrusted(context: Context, clientId: String): Boolean {
        val id = clientId.trim()
        if (id.isEmpty()) return false
        if (AppPreferences.isTrustedDevice(context, id)) return true
        val until = onceApproved[id] ?: return false
        if (until > System.currentTimeMillis()) return true
        onceApproved.remove(id)
        return false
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
        if (prompt.kind == KIND_PC) {
            declinedPcs[prompt.deviceId] = System.currentTimeMillis()
            if (pcPromptByClient[prompt.deviceId] == prompt.id) {
                pcPromptByClient.remove(prompt.deviceId)
            }
        } else {
            askedAt.putIfAbsent(prompt.id, prompt.at)
            answers[prompt.id] = false
        }
    }
}
