package com.example.kineto.network

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.kineto.service.KinetoServerService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

/**
 * The handshake for a Wi-Fi file offer.
 *
 * The sending phone asks first, this phone answers (the user, or "Always accept"), and
 * only then does the data start. The server and the Compose dialog share this object.
 *
 * The receiver socket is the embedded Ktor server in [KinetoServerService]. It binds to
 * [LISTEN_HOST] (0.0.0.0) so every Wi-Fi / hotspot interface can reach it, and the port
 * it actually listens on is exposed here as [activePort]. Discovery beacons, QR codes
 * and NFC handshakes all read the same port.
 */
object LanInbox {

    const val LISTEN_HOST = "0.0.0.0"
    const val DEFAULT_PORT = 8080

    private const val TAG = "LanInbox"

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
        val at: Long
    )

    private const val OFFER_LIFETIME_MS = 120_000L

    private val _offer = MutableStateFlow<Offer?>(null)
    val offer: StateFlow<Offer?> = _offer.asStateFlow()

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
        _offer.value = offer
    }

    fun decide(id: String, accepted: Boolean) {
        // An offer that was auto-accepted never went through propose(), so it still
        // needs a timestamp or decision() would treat it as unknown.
        askedAt.putIfAbsent(id, System.currentTimeMillis())
        answers[id] = accepted
        if (_offer.value?.id == id) _offer.value = null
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
        if (_offer.value?.id == id) _offer.value = null
    }

    /** Drops offers nobody answered, so a stuck dialog cannot block the next send. */
    fun clearStale() {
        val now = System.currentTimeMillis()
        for (id in askedAt.keys.toList()) {
            val asked = askedAt[id] ?: continue
            if (now - asked > OFFER_LIFETIME_MS) forget(id)
        }
    }
}
