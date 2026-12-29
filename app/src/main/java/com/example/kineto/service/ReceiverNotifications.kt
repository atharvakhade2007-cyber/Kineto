package com.example.kineto.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import com.example.kineto.transfer.NotificationRateGate
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Single owner for transfer notifications: one fixed ID and one channel per slot.
 *
 * Routes and workers never post here directly; the foreground services ask this object.
 * Every update passes through one per-slot rate gate, so bursts are coalesced instead
 * of being shed by Android. Updates with the same content key are dropped, and a
 * terminal state is emitted at most once per transfer key, so a retry or a finally
 * block cannot post a duplicate. The notification ID/channel never changes during a
 * transfer, so the entry updates in place and never disappears and reappears.
 */
object ReceiverNotifications {

    const val SERVER_NOTIFICATION_ID = 1001
    const val SERVER_CHANNEL_ID = "kineto_server"
    const val SERVER_ALERT_NOTIFICATION_ID = 1002
    const val SERVER_ALERT_CHANNEL_ID = "kineto_transfer_alert"
    const val NEARBY_NOTIFICATION_ID = 1003
    const val NEARBY_CHANNEL_ID = "kineto_nearby"

    enum class Slot(
        val id: Int,
        val channelId: String,
        val channelName: String,
        val description: String,
        val importance: Int = NotificationManager.IMPORTANCE_LOW
    ) {
        SERVER(
            SERVER_NOTIFICATION_ID,
            SERVER_CHANNEL_ID,
            "Kineto Server",
            "Shows the file sharing server address and PIN"
        ),
        NEARBY(
            NEARBY_NOTIFICATION_ID,
            NEARBY_CHANNEL_ID,
            "Nearby Phones",
            "Shown while this phone is visible or transferring nearby"
        ),

        /** Transfer progress and terminal results live outside the foreground ID. */
        SERVER_ALERT(
            SERVER_ALERT_NOTIFICATION_ID,
            SERVER_ALERT_CHANNEL_ID,
            "Transfer alerts",
            "Shows active PC transfers and their finished or failed result",
            NotificationManager.IMPORTANCE_DEFAULT
        )
    }

    private const val TAG = "ReceiverNotifications"
    private const val TERMINAL_HISTORY = 64

    private data class Pending(
        val context: Context,
        val slot: Slot,
        val key: String,
        val build: () -> Notification,
        val terminalId: String? = null
    )

    private val lock = Any()
    private val channelReady = HashSet<String>()
    private val lastKey = HashMap<Slot, String>()
    private val terminalKeys = LinkedHashSet<String>()
    private val pendingTerminals = HashSet<String>()
    private val gates = HashMap<Slot, NotificationRateGate<Pending>>()
    private val scheduled = HashMap<Slot, ScheduledFuture<*>>()
    private val scheduler = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "kineto-notifications").apply { isDaemon = true }
    }

    /** Creates the low-importance channel once. This is the only channel creator. */
    fun ensureChannel(context: Context, slot: Slot) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        synchronized(lock) {
            if (slot.channelId in channelReady) return
        }
        val app = context.applicationContext
        val manager = app.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return
        val channel = NotificationChannel(
            slot.channelId,
            slot.channelName,
            slot.importance
        ).apply {
            description = slot.description
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
        }
        manager.createNotificationChannel(channel)
        synchronized(lock) { channelReady.add(slot.channelId) }
    }

    /** Posts [build] unless [key] was already posted for [slot]. */
    fun post(context: Context, slot: Slot, key: String, build: () -> Notification): Boolean {
        val app = context.applicationContext
        ensureChannel(app, slot)
        synchronized(lock) {
            if (lastKey[slot] == key) return false
            if (!notificationsEnabledLocked(app)) {
                lastKey.remove(slot)
                return false
            }
            val gate = gates.getOrPut(slot) { NotificationRateGate() }
            val now = SystemClock.elapsedRealtime()
            val decision = gate.offer(now, Pending(app, slot, key, build))
            return applyDecisionLocked(slot, decision)
        }
    }

    /** Records a notification posted by startForeground, so the next post is not a copy. */
    fun noteForeground(slot: Slot, key: String) {
        synchronized(lock) { lastKey[slot] = key }
    }

    /**
     * Posts a terminal state at most once for [transferKey]. Returns true when it was
     * posted immediately; a deferred terminal is still guaranteed to be delivered.
     * A second call from a retry or a finally block posts nothing.
     */
    fun postTerminalOnce(
        context: Context,
        slot: Slot,
        transferKey: String,
        key: String,
        build: () -> Notification
    ): Boolean {
        val app = context.applicationContext
        ensureChannel(app, slot)
        val terminalId = "${slot.name}:$transferKey"
        synchronized(lock) {
            if (terminalId in terminalKeys) return false
            if (lastKey[slot] == key) {
                markTerminalLocked(terminalId)
                return false
            }
            if (terminalId in pendingTerminals) return false
            if (!notificationsEnabledLocked(app)) {
                lastKey.remove(slot)
                return false
            }
            pendingTerminals.add(terminalId)
            val gate = gates.getOrPut(slot) { NotificationRateGate() }
            val now = SystemClock.elapsedRealtime()
            val decision = gate.offer(
                now,
                Pending(app, slot, key, build, terminalId),
                protected = true
            )
            return applyDecisionLocked(slot, decision)
        }
    }

    /** Forgets terminal history for a transfer key when a new transfer starts. */
    fun beginTransfer(slot: Slot, transferKey: String) {
        synchronized(lock) {
            terminalKeys.remove("${slot.name}:$transferKey")
            lastKey.remove(slot)
        }
    }

    /** Clears only the duplicate-update key, so the next post always runs. */
    fun resetKey(slot: Slot) {
        synchronized(lock) { lastKey.remove(slot) }
    }

    /** Re-posts the current state on demand (Universal Refresh), bypassing dedupe. */
    fun resync(
        context: Context,
        slot: Slot,
        key: String,
        build: () -> Notification
    ): Boolean {
        synchronized(lock) { lastKey.remove(slot) }
        return post(context, slot, "resync:$key", build)
    }

    private fun notificationsEnabledLocked(app: Context): Boolean {
        val manager = NotificationManagerCompat.from(app)
        return runCatching { manager.areNotificationsEnabled() }.getOrDefault(true)
    }

    private fun applyDecisionLocked(
        slot: Slot,
        decision: NotificationRateGate.Decision<Pending>
    ): Boolean {
        val emitted = decision.emit?.let { deliverLocked(it) } ?: false
        if (decision.waitMs > 0L) scheduleLocked(slot, decision.waitMs)
        return emitted
    }

    private fun deliverLocked(item: Pending): Boolean {
        val manager = NotificationManagerCompat.from(item.context)
        if (!notificationsEnabledLocked(item.context)) {
            lastKey.remove(item.slot)
            item.terminalId?.let { pendingTerminals.remove(it) }
            return false
        }
        val notification = try {
            item.build()
        } catch (e: Exception) {
            Log.w(TAG, "Could not build notification", e)
            item.terminalId?.let { pendingTerminals.remove(it) }
            return false
        }
        return try {
            manager.notify(item.slot.id, notification)
            lastKey[item.slot] = item.key
            item.terminalId?.let {
                pendingTerminals.remove(it)
                markTerminalLocked(it)
            }
            true
        } catch (e: SecurityException) {
            Log.d(TAG, "Notification permission not granted", e)
            item.terminalId?.let { pendingTerminals.remove(it) }
            false
        } catch (e: Exception) {
            Log.w(TAG, "Could not update notification", e)
            item.terminalId?.let { pendingTerminals.remove(it) }
            false
        }
    }

    private fun scheduleLocked(slot: Slot, waitMs: Long) {
        val existing = scheduled[slot]
        if (existing != null && !existing.isDone) return
        val delay = waitMs.coerceAtLeast(1L)
        scheduled[slot] = scheduler.schedule(
            { drainSlot(slot) },
            delay,
            TimeUnit.MILLISECONDS
        )
    }

    private fun drainSlot(slot: Slot) {
        synchronized(lock) {
            scheduled.remove(slot)
            val gate = gates[slot] ?: return
            val decision = gate.poll(SystemClock.elapsedRealtime())
            if (decision.idle) return
            applyDecisionLocked(slot, decision)
        }
    }

    private fun markTerminalLocked(terminalId: String) {
        terminalKeys.add(terminalId)
        while (terminalKeys.size > TERMINAL_HISTORY) {
            terminalKeys.remove(terminalKeys.first())
        }
    }
}
