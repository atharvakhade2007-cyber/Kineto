package com.example.kineto.transfer

import java.util.ArrayDeque

/**
 * Coalescing rate gate for in-place notification updates on one fixed notification slot.
 *
 * At most one update is emitted per [minIntervalMs]. Bursts inside the window are
 * collapsed so only the latest state is posted when the window opens; a terminal
 * ("protected") update is never discarded in favour of later progress, and consecutive
 * terminal updates are delivered in order. The caller always updates the same
 * notification ID/channel, so the entry never disappears and reappears.
 */
class NotificationRateGate<K : Any>(val minIntervalMs: Long = DEFAULT_MIN_INTERVAL_MS) {

    data class Decision<K : Any>(val emit: K?, val waitMs: Long) {
        val idle: Boolean get() = emit == null && waitMs <= 0L
    }

    private data class Held<K : Any>(val payload: K, val protected: Boolean)

    private val queue = ArrayDeque<Held<K>>()
    private var lastEmitAt: Long? = null

    init {
        require(minIntervalMs > 0L) { "minIntervalMs must be positive" }
    }

    /**
     * Offers an update at [now]. The result either carries the payload to emit
     * immediately or the wait until [poll] should emit the coalesced update.
     */
    fun offer(now: Long, payload: K, protected: Boolean = false): Decision<K> {
        if (isOpen(now) && queue.isEmpty()) {
            lastEmitAt = now
            return Decision(payload, 0L)
        }
        enqueue(payload, protected)
        return emitHeadIfOpen(now)
    }

    /** Called when a scheduled wait elapses. */
    fun poll(now: Long): Decision<K> {
        if (queue.isEmpty()) return Decision(null, 0L)
        return emitHeadIfOpen(now)
    }

    fun hasPending(): Boolean = queue.isNotEmpty()

    fun clear() {
        queue.clear()
        lastEmitAt = null
    }

    private fun emitHeadIfOpen(now: Long): Decision<K> {
        if (!isOpen(now)) return Decision(null, waitFor(now))
        val head = queue.removeFirst()
        lastEmitAt = now
        val wait = if (queue.isEmpty()) 0L else minIntervalMs
        return Decision(head.payload, wait)
    }

    private fun enqueue(payload: K, protected: Boolean) {
        if (protected) {
            // A terminal result replaces any trailing un-emitted progress, but queues
            // behind earlier terminal results so none is skipped.
            while (true) {
                val last = queue.peekLast() ?: break
                if (last.protected) break
                queue.removeLast()
            }
        } else {
            val last = queue.peekLast()
            if (last != null && !last.protected) {
                // Latest non-terminal state replaces the older pending one.
                queue.removeLast()
            }
        }
        queue.addLast(Held(payload, protected))
    }

    private fun isOpen(now: Long): Boolean {
        val last = lastEmitAt ?: return true
        return now < last || now - last >= minIntervalMs
    }

    private fun waitFor(now: Long): Long {
        val last = lastEmitAt ?: return 0L
        if (now < last) return 0L
        return (last + minIntervalMs - now).coerceAtLeast(1L)
    }

    companion object {
        /** Below Android's ~5 updates/second shedding threshold, with headroom. */
        const val MIN_INTERVAL_MS = 300L
        const val DEFAULT_MIN_INTERVAL_MS = MIN_INTERVAL_MS
    }
}
