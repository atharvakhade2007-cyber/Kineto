package com.example.kineto.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationManagerCompat

/**
 * Single owner for transfer notifications: one fixed ID and one channel per slot.
 *
 * Routes and workers never post here directly; the foreground services ask this object.
 * Updates with the same content key are dropped, and a terminal state is emitted at most
 * once per transfer key, so a retry or a finally block cannot post a duplicate.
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

    private val lock = Any()
    private val channelReady = HashSet<String>()
    private val lastKey = HashMap<Slot, String>()
    private val terminalKeys = LinkedHashSet<String>()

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
        ensureChannel(context, slot)
        synchronized(lock) {
            if (lastKey[slot] == key) return false
            val manager = NotificationManagerCompat.from(context.applicationContext)
            // Without the permission or with notifications off, skip quietly and do not
            // record the key, so the same state posts as soon as it is enabled again.
            val enabled = runCatching { manager.areNotificationsEnabled() }.getOrDefault(true)
            if (!enabled) {
                lastKey.remove(slot)
                return false
            }
            val notification = build()
            return try {
                manager.notify(slot.id, notification)
                lastKey[slot] = key
                true
            } catch (e: SecurityException) {
                Log.d(TAG, "Notification permission not granted", e)
                false
            } catch (e: Exception) {
                Log.w(TAG, "Could not update notification", e)
                false
            }
        }
    }

    /** Records a notification posted by startForeground, so the next post is not a copy. */
    fun noteForeground(slot: Slot, key: String) {
        synchronized(lock) { lastKey[slot] = key }
    }

    /**
     * Posts a terminal state at most once for [transferKey]. Returns true when it ran.
     * A second call from a retry or a finally block posts nothing.
     */
    fun postTerminalOnce(
        context: Context,
        slot: Slot,
        transferKey: String,
        key: String,
        build: () -> Notification
    ): Boolean {
        synchronized(lock) {
            val id = "${slot.name}:$transferKey"
            if (id in terminalKeys) return false
            val sent = post(context, slot, key, build)
            // Record the terminal state only after it was actually shown, or when the
            // exact same notification key was already on screen. A transient failure
            // must leave the terminal state eligible for a later retry.
            if (sent || lastKey[slot] == key) {
                terminalKeys.add(id)
                while (terminalKeys.size > TERMINAL_HISTORY) {
                    terminalKeys.remove(terminalKeys.first())
                }
            }
            return sent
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
}
