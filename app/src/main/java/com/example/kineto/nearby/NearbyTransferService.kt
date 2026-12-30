package com.example.kineto.nearby

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.kineto.MainActivity
import com.example.kineto.R
import com.example.kineto.service.KinetoServerService
import com.example.kineto.service.ReceiverNotifications
import com.example.kineto.transfer.TransferFormat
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
        const val NOTIFICATION_ID = ReceiverNotifications.NEARBY_NOTIFICATION_ID
        /** Both startForeground and notify updates use this untagged id pair. */
        @JvmField val NOTIFICATION_TAG: String? = null

        @Volatile
        private var runningInstance: NearbyTransferService? = null

        /** Re-posts the current notification from the single owner (Universal Refresh). */
        fun resyncNotification() {
            runningInstance?.forceResyncNotification()
        }

        const val ACTION_START = "com.example.kineto.nearby.action.START"
        const val ACTION_STOP = "com.example.kineto.nearby.action.STOP"
        const val ACTION_CANCEL_TRANSFER = "com.example.kineto.nearby.action.CANCEL_TRANSFER"

        private const val EXTRA_SESSION_ID = "com.example.kineto.nearby.extra.SESSION_ID"
        private const val EXTRA_CORRELATION_ID = "com.example.kineto.nearby.extra.CORRELATION_ID"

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
         * an exception there would abort the transfer handshake, so it is swallowed and
         * reported to the caller so it can retry from a visible window.
         */
        fun startIfPermitted(context: Context): Boolean =
            runCatching { start(context) }
                .onFailure { Log.w("NearbyTransfer", "Foreground service not allowed now", it) }
                .isSuccess

        fun stop(context: Context) {
            val intent = Intent(context, NearbyTransferService::class.java)
                .setAction(ACTION_STOP)
            try {
                context.applicationContext.startService(intent)
            } catch (e: Exception) {
                Log.w("NearbyTransfer", "Could not stop the transfer service", e)
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var progressJob: Job? = null

    @Volatile
    private var latestStartId = -1

    @Volatile
    private var enteredForeground = false

    /** Terminal sessions usually clear via the HUD; this is the fallback when no HUD runs. */
    private var terminalSessionId: Long? = null
    private var terminalSince = 0L

    override fun onCreate() {
        super.onCreate()
        runningInstance = this
        ReceiverNotifications.ensureChannel(this, ReceiverNotifications.Slot.NEARBY)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action == ACTION_STOP || action == ACTION_CANCEL_TRANSFER) {
            // A delayed stop/cancel from an older start must never tear down a newer one.
            if (startId < latestStartId) return START_NOT_STICKY
        }
        latestStartId = maxOf(latestStartId, startId)
        if (action == ACTION_STOP) {
            // A stale stop racing a new transfer must not remove its foreground service
            // or notification.
            if (hasLiveWork()) return START_NOT_STICKY
            enteredForeground = false
            stopForeground(true)
            cancelNotification(this)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (action == ACTION_CANCEL_TRANSFER) {
            val targetId = intent.getLongExtra(EXTRA_SESSION_ID, -1L)
            val targetCorrelation = intent.getStringExtra(EXTRA_CORRELATION_ID)
            val current = NearbyTransferManager.session.value
            if (targetId > 0L) {
                val matches = current != null && !current.isTerminal &&
                    current.id == targetId &&
                    (targetCorrelation.isNullOrBlank() ||
                        current.correlationId == targetCorrelation)
                if (!matches) {
                    // A duplicate/old Stop action must not cancel the next transfer.
                    ensureForeground()
                    updateNotification()
                    return START_NOT_STICKY
                }
            }
            NearbyTransferManager.cancelActive()
            ensureForeground()
            updateNotification()
            startProgressUpdates()
            return START_NOT_STICKY
        }
        ensureForeground()
        startProgressUpdates()
        return START_NOT_STICKY
    }

    private fun hasLiveWork(): Boolean {
        val session = NearbyTransferManager.session.value
        return (session != null && !session.isTerminal) ||
            NearbyTransferManager.transfers.value.any {
                it.state == NearbyTransferManager.State.ACTIVE
            } ||
            NearbyTransferManager.isAdvertising.value
    }

    private fun ensureForeground() {
        if (!enteredForeground) {
            enteredForeground = true
            enterForeground()
        } else {
            updateNotification()
        }
    }

    /** Enters the foreground with the fixed ID and records the posted key. */
    private fun enterForeground() {
        startForeground(NOTIFICATION_ID, buildNotification())
        ReceiverNotifications.noteForeground(
            ReceiverNotifications.Slot.NEARBY,
            notificationKey(NearbyTransferManager.session.value)
        )
    }

    /**
     * Refreshes the progress notification a few times per second while a transfer is
     * active. If this service was only keeping a one-off tap transfer alive, it shuts
     * itself down once the HUD has dismissed the session and nothing is advertising.
     */
    private fun startProgressUpdates() {
        if (progressJob?.isActive == true) return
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
                        enteredForeground = false
                        if (latestStartId >= 0) stopSelf(latestStartId) else stopSelf()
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
        val serverOwnsTransfer = KinetoServerService.isReceivingTransfer()
        if (session == null || serverOwnsTransfer) {
            return "idle:${NearbyTransferManager.isAdvertising.value}:$serverOwnsTransfer"
        }
        return buildString {
            append(session.correlationId?.takeIf { it.isNotBlank() } ?: session.id)
            append(':')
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

    private fun buildNotification(): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(
            this,
            ReceiverNotifications.Slot.NEARBY.channelId
        )
            .setSmallIcon(R.drawable.ic_stat_kineto)
            .setColor(0xFFFFFFFF.toInt())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openApp)

        val session = NearbyTransferManager.session.value
        val serverOwnsTransfer = session != null && KinetoServerService.isReceivingTransfer()
        val transferActive = !serverOwnsTransfer &&
            ((session != null && !session.isTerminal) ||
                NearbyTransferManager.transfers.value.any {
                    it.state == NearbyTransferManager.State.ACTIVE
                })
        if (transferActive) {
            val cancelIntent = Intent(this, NearbyTransferService::class.java)
                .setAction(ACTION_CANCEL_TRANSFER)
            if (session != null) {
                cancelIntent
                    .putExtra(EXTRA_SESSION_ID, session.id)
                    .putExtra(EXTRA_CORRELATION_ID, session.correlationId)
            }
            val cancelTransfer = PendingIntent.getService(
                this,
                1,
                cancelIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Stop",
                cancelTransfer
            )
        }
        if (session == null || serverOwnsTransfer) {
            val waitingForTapChoice = NearbyTransferManager.isTapChoicePending()
            builder
                .setContentTitle("Kineto")
                .setContentText(if (waitingForTapChoice) "Tap to share" else "Receiving on")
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
                    "${session.percent}% · ${TransferFormat.bytes(session.bytes)} of ${TransferFormat.bytes(session.total)}"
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

    private fun forceResyncNotification() {
        ReceiverNotifications.resync(
            this,
            ReceiverNotifications.Slot.NEARBY,
            notificationKey(NearbyTransferManager.session.value)
        ) { buildNotification() }
    }

    private fun updateNotification() {
        val session = NearbyTransferManager.session.value
        val key = notificationKey(session)
        if (session != null && session.isTerminal &&
            !KinetoServerService.isReceivingTransfer()
        ) {
            ReceiverNotifications.postTerminalOnce(
                this,
                ReceiverNotifications.Slot.NEARBY,
                "session:${session.correlationId?.takeIf { it.isNotBlank() } ?: session.id}:${session.id}",
                key
            ) { buildNotification() }
        } else {
            ReceiverNotifications.post(
                this,
                ReceiverNotifications.Slot.NEARBY,
                key
            ) { buildNotification() }
        }
    }

    override fun onDestroy() {
        val ownsService = runningInstance === this
        if (ownsService) runningInstance = null
        progressJob?.cancel()
        progressJob = null
        enteredForeground = false
        latestStartId = -1
        runCatching { stopForeground(true) }
        // A late destroy from an older instance must not clear a newer instance's card.
        if (ownsService || runningInstance == null) cancelNotification(this)
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
