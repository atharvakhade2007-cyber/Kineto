package com.example.kineto.network

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

/**
 * The handshake for a Wi-Fi file offer.
 *
 * The sending phone asks first, this phone answers (the user, or "Always accept"), and
 * only then does the data start. The server and the Compose dialog share this object.
 */
object LanInbox {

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
