package com.example.kineto.nearby

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.kineto.MainActivity
import com.example.kineto.R
import com.example.kineto.transfer.TransferSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Keeps the process alive (with a low-priority notification) while this phone is
 * discoverable or transferring files, so a large transfer survives the screen turning off.
 *
 * The notification doubles as a progress bar on both phones: the sender sees the outgoing
 * percentage and the receiver sees the incoming one.
 */
class NearbyTransferService : Service() {

    companion object {
        const val NOTIFICATION_ID = 1002
        /** Both startForeground and notify updates use this untagged id pair. */
        @JvmField val NOTIFICATION_TAG: String? = null
        private const val CHANNEL_ID = "kineto_nearby"

        const val ACTION_START = "com.example.kineto.nearby.action.START"
        const val ACTION_STOP = "com.example.kineto.nearby.action.STOP"

        /** Removes the visibility/progress notification with its exact tag/id pair. */
        fun cancelNotification(context: Context) {
            runCatching {
                NotificationManagerCompat.from(context.applicationContext)
                    .cancel(NOTIFICATION_TAG, NOTIFICATION_ID)
            }
        }

        fun start(context: Context) {
            val intent = Intent(context, NearbyTransferService::class.java)
                .setAction(ACTION_START)
            ContextCompat.startForegroundService(context.applicationContext, intent)
        }

        /**
         * Starts the service when the platform allows it. NFC callbacks and other
         * background entry points cannot start a foreground service on Android 12+, and
         * an exception there would abort the transfer handshake, so it is swallowed.
         */
        fun startIfPermitted(context: Context) {
            runCatching { start(context) }
                .onFailure { Log.w("NearbyTransfer", "Foreground service not allowed now", it) }
        }

        fun stop(context: Context) {
            val intent = Intent(context, NearbyTransferService::class.java)
                .setAction(ACTION_STOP)
            try {
                context.applicationContext.startService(intent)
            } catch (_: Exception) {
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var progressJob: Job? = null

    /** Terminal sessions usually clear via the HUD; this is the fallback when no HUD runs. */
    private var terminalSessionId: Long? = null
    private var terminalSince = 0L

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopForeground(true)
            cancelNotification(this)
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(NOTIFICATION_ID, buildNotification())
        startProgressUpdates()
        return START_NOT_STICKY
    }

    /**
     * Refreshes the progress notification a few times per second while a transfer is
     * active. If this service was only keeping a one-off tap transfer alive, it shuts
     * itself down once the HUD has dismissed the session and nothing is advertising.
     */
    private fun startProgressUpdates() {
        if (progressJob != null) return
        progressJob = scope.launch {
            var lastKey: String? = null
            while (isActive) {
                val session = NearbyTransferManager.session.value
                val key = notificationKey(session)
                if (key != lastKey) {
                    lastKey = key
                    updateNotification()
                }

                // The HUD normally dismisses a finished session. When no HUD is running
                // (background transfer with the overlay animation off), clear it here so
                // the notification can go back to the sharing state instead of showing
                // "File sent" forever.
                if (session != null && session.isTerminal) {
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (terminalSessionId != session.id) {
                        terminalSessionId = session.id
                        terminalSince = now
                    } else if (NearbyTransferManager.isAdvertising.value &&
                        now - terminalSince >= 4_000L
                    ) {
                        NearbyTransferManager.dismissSession(session.id)
                    }
                } else {
                    terminalSessionId = null
                }

                val idle = isIdle()
                if (idle) {
                    // Keep the last "sent/received" state visible briefly, then stop.
                    delay(2_500L)
                    if (isIdle()) {
                        NearbyTransferManager.session.value
                            ?.takeIf { it.isTerminal }
                            ?.let { NearbyTransferManager.dismissSession(it.id) }
                        stopForeground(true)
                        cancelNotification(this@NearbyTransferService)
                        stopSelf()
                        return@launch
                    }
                } else {
                    delay(400L)
                }
            }
        }
    }

    /**
     * True when this service is only alive for a finished one-off transfer. While the
     * phone is advertising, the service keeps running to stay discoverable.
     */
    private fun isIdle(): Boolean {
        val session = NearbyTransferManager.session.value
        return (session == null || session.isTerminal) &&
            !NearbyTransferManager.isAdvertising.value &&
            NearbyTransferManager.transfers.value.none {
                it.state == NearbyTransferManager.State.ACTIVE
            }
    }

    private fun notificationKey(session: TransferSession?): String {
        if (session == null) {
            return "idle:${NearbyTransferManager.isAdvertising.value}"
        }
        return buildString {
            append(session.id)
            append(':')
            append(session.phase)
            append(':')
            append(session.outgoing)
            append(':')
            append(session.bytes)
            append(':')
            append(session.total)
            append(':')
            append(session.fileName)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Nearby Phones",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shown while this phone is visible or transferring nearby"
                setShowBadge(false)
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_kineto)
            .setColor(0xFFFFFFFF.toInt())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openApp)

        val session = NearbyTransferManager.session.value
        if (session == null) {
            builder
                .setContentTitle("Kineto")
                .setContentText("Receiving on")
        } else {
            val outgoing = session.outgoing
            val title = when (session.phase) {
                TransferSession.Phase.COMPLETED ->
                    if (outgoing) "File sent" else "File received"
                TransferSession.Phase.FAILED -> "Transfer failed"
                else ->
                    if (outgoing) "Sending ${session.fileName}" else "Receiving ${session.fileName}"
            }
            val text = when (session.phase) {
                TransferSession.Phase.HANDSHAKING -> "Connecting to the other phone…"
                TransferSession.Phase.COMPLETED -> "Tap to open Kineto"
                TransferSession.Phase.FAILED -> "Move the phones closer and try again"
                else -> if (session.total > 0L) {
                    "${session.percent}% · ${humanSize(session.bytes)} of ${humanSize(session.total)}"
                } else {
                    "Preparing file…"
                }
            }
            builder.setContentTitle(title).setContentText(text)

            when {
                session.phase == TransferSession.Phase.HANDSHAKING ||
                    (session.phase == TransferSession.Phase.FLOWING && session.total <= 0L) ->
                    builder.setProgress(0, 0, true)

                session.phase == TransferSession.Phase.COMPLETED ->
                    builder.setProgress(100, 100, false)

                session.phase == TransferSession.Phase.FAILED ->
                    builder.setProgress(0, 0, false)

                else -> builder.setProgress(100, session.percent, false)
            }
        }

        return builder.build()
    }

    private fun updateNotification() {
        try {
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, buildNotification())
        } catch (e: SecurityException) {
            Log.d("NearbyTransfer", "Notification permission not granted", e)
        } catch (e: Exception) {
            Log.w("NearbyTransfer", "Could not update notification", e)
        }
    }

    private fun humanSize(bytes: Long): String = when {
        bytes <= 0L -> "0 B"
        bytes >= 1_000_000_000L -> "%.1f GB".format(bytes / 1_000_000_000.0)
        bytes >= 1_000_000L -> "%.1f MB".format(bytes / 1_000_000.0)
        bytes >= 1_000L -> "%.0f KB".format(bytes / 1_000.0)
        else -> "$bytes B"
    }

    override fun onDestroy() {
        progressJob?.cancel()
        progressJob = null
        runCatching { stopForeground(true) }
        cancelNotification(this)
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
