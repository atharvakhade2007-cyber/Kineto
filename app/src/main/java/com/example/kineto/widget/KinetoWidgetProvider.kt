package com.example.kineto.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import com.example.kineto.MainActivity
import com.example.kineto.R
import com.example.kineto.model.QueuedItem
import com.example.kineto.nearby.NearbyTransferManager
import com.example.kineto.prefs.AppPreferences
import com.example.kineto.privacy.PrivacyControls
import com.example.kineto.repository.HistoryStore
import com.example.kineto.repository.TransferQueueRepository
import com.example.kineto.service.KinetoServerService
import com.example.kineto.transfer.TransferFormat

private data class ActiveSnapshot(
    val percent: Int,
    val line: String,
    val meta: String
)

private data class WidgetSnapshot(
    val privacy: Boolean,
    val locked: Boolean,
    val incognito: Boolean,
    val subtitle: String,
    val privacyText: String,
    val active: ActiveSnapshot?,
    val recent: List<String>,
    val sent: Boolean,
    val armed: Boolean,
    val stateIndex: Int,
    val activeLine: String,
    val recentLine: String,
    val idleLine: String,
    val showPulse: Boolean,
    val pulseAlpha: Float
)

/**
 * One resizable Kineto home-screen widget with compact (4x1), standard (4x2) and full
 * utility (4x3) layouts.
 *
 * Updates are throttled to one per second while a transfer or Tap countdown is live,
 * and immediate for button actions or privacy changes. State changes use a ViewFlipper
 * with short alpha/translate animations; progress and pulse updates use RemoteViews so
 * the launcher can animate them without rebuilding the app UI.
 */
class KinetoWidgetProvider : AppWidgetProvider() {

    companion object {
        const val ACTION_WIDGET_STOP = "com.example.kineto.widget.action.STOP_SERVER"
        const val ACTION_WIDGET_LOCK = "com.example.kineto.widget.action.LOCK"
        const val ACTION_WIDGET_TAP_RESET = "com.example.kineto.widget.action.TAP_RESET"

        private const val UPDATE_THROTTLE_MS = 1_000L

        private val handler = Handler(Looper.getMainLooper())
        private var appContext: Context? = null
        private var scheduled = false
        private var lastRenderAt = 0L

        private val renderRunnable = object : Runnable {
            override fun run() {
                scheduled = false
                val context = appContext ?: return
                renderAll(context)
            }
        }

        internal fun markRendered() {
            lastRenderAt = SystemClock.elapsedRealtime()
        }

        /** Coalesces bursty repository updates into at most one refresh per second. */
        fun requestUpdate(context: Context, immediate: Boolean = false) {
            val app = context.applicationContext
            appContext = app
            handler.post {
                if (immediate) {
                    handler.removeCallbacks(renderRunnable)
                    scheduled = true
                    handler.postDelayed(renderRunnable, 0L)
                } else if (!scheduled) {
                    val now = SystemClock.elapsedRealtime()
                    val wait = (lastRenderAt + UPDATE_THROTTLE_MS - now).coerceAtLeast(0L)
                    scheduled = true
                    handler.postDelayed(renderRunnable, wait)
                }
            }
        }
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        requestUpdate(context, immediate = true)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        // Render at once with the options Android just gave us, so a resize never waits
        // for the throttle or picks up a stale bundle from the manager.
        renderWidget(context, appWidgetManager, appWidgetId, newOptions)
        markRendered()
    }

    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            ACTION_WIDGET_STOP -> {
                TransferQueueRepository.setServerRunning(false)
                KinetoServerService.stopPc(context)
                requestUpdate(context, immediate = true)
            }
            ACTION_WIDGET_LOCK -> {
                // Immediate lock: no activity and no PIN prompt.
                PrivacyControls.lockSession(context)
                requestUpdate(context, immediate = true)
            }
            ACTION_WIDGET_TAP_RESET -> {
                KinetoWidgetState.clearExpired(context)
                requestUpdate(context, immediate = true)
            }
            else -> super.onReceive(context, intent)
        }
    }
}

private fun renderAll(context: Context) {
    KinetoWidgetProvider.markRendered()
    AppPreferences.ensureLoaded(context)
    // A widget update can be the first process start. Wipe Incognito leftovers before
    // the stores read their files back into memory.
    PrivacyControls.ensureIncognitoCleanup(context)
    TransferQueueRepository.init(context)
    NearbyTransferManager.init(context)
    HistoryStore.init(context)
    KinetoWidgetState.clearExpired(context)

    val manager = AppWidgetManager.getInstance(context)
    val ids = manager.getAppWidgetIds(
        ComponentName(context, KinetoWidgetProvider::class.java)
    )
    val now = System.currentTimeMillis()
    val active = TransferQueueRepository.queue.value.any {
        QueuedItem.isActive(it.status)
    } || NearbyTransferManager.transfers.value.any {
        it.state == NearbyTransferManager.State.ACTIVE
    } || KinetoWidgetState.armedUntil(context) > now ||
        KinetoWidgetState.sentUntil(context) > now

    if (ids.isNotEmpty()) {
        ids.forEach { widgetId -> renderWidget(context, manager, widgetId) }
    }
    if (active && ids.isNotEmpty()) {
        KinetoWidgetProvider.requestUpdate(context)
    }
}

private fun renderWidget(
    context: Context,
    manager: AppWidgetManager,
    widgetId: Int,
    optionsOverride: Bundle? = null
) {
    val options = optionsOverride ?: manager.getAppWidgetOptions(widgetId)
    val minHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)
    val minWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)
    val layout = when {
        minHeight >= 160 && minWidth >= 180 -> R.layout.widget_kineto_full
        minHeight >= 80 -> R.layout.widget_kineto_standard
        else -> R.layout.widget_kineto_compact
    }
    val compact = layout == R.layout.widget_kineto_compact
    val full = layout == R.layout.widget_kineto_full

    val snapshot = buildSnapshot(context)
    val views = RemoteViews(context.packageName, layout)
    val pulseVisibility = if (snapshot.showPulse) View.VISIBLE else View.INVISIBLE

    views.setTextViewText(
        R.id.widgetStatePrivacy,
        if (snapshot.privacy) snapshot.privacyText else snapshot.activeLine
    )
    views.setTextViewText(R.id.widgetStateActive, snapshot.activeLine)
    views.setTextViewText(R.id.widgetStateRecent, snapshot.recentLine)
    views.setTextViewText(R.id.widgetStateIdle, snapshot.idleLine)
    views.setDisplayedChild(R.id.widgetStateFlip, snapshot.stateIndex)
    views.setViewVisibility(R.id.widgetPulse, pulseVisibility)
    views.setFloat(R.id.widgetPulse, "setAlpha", snapshot.pulseAlpha)

    if (!compact) {
        views.setTextViewText(R.id.widgetSubtitle, snapshot.subtitle)
        val showProgress = snapshot.active != null && !snapshot.privacy
        views.setViewVisibility(
            R.id.widgetProgressWrap,
            if (showProgress) View.VISIBLE else View.GONE
        )
        if (showProgress && snapshot.active != null) {
            views.setProgressBar(R.id.widgetProgress, 100, snapshot.active.percent, false)
            views.setTextViewText(R.id.widgetActiveMeta, snapshot.active.meta)
        }
        if (full) {
            val showRecent = !snapshot.privacy && snapshot.recent.isNotEmpty()
            views.setViewVisibility(
                R.id.widgetRecentBox,
                if (showRecent) View.VISIBLE else View.GONE
            )
            if (showRecent) {
                views.setTextViewText(R.id.widgetRecent1, snapshot.recent.getOrElse(0) { "" })
                views.setTextViewText(R.id.widgetRecent2, snapshot.recent.getOrElse(1) { "" })
                views.setTextViewText(R.id.widgetRecent3, snapshot.recent.getOrElse(2) { "" })
            }
        }
    }

    val stopLabel = context.getString(
        if (compact) R.string.widget_stop_short else R.string.widget_stop
    )
    val lockLabel = if (snapshot.locked) "LOCKED" else context.getString(R.string.widget_lock)
    val tapLabel = when {
        snapshot.sent -> "SENT"
        snapshot.armed -> if (compact) "WAITING" else "WAITING..."
        else -> context.getString(
            if (compact) R.string.widget_tap_short else R.string.widget_tap
        )
    }
    views.setTextViewText(R.id.widgetStop, stopLabel)
    views.setTextViewText(R.id.widgetLock, lockLabel)
    views.setTextViewText(R.id.widgetTap, tapLabel)

    val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    val openIntent = Intent(context, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    val openPending = PendingIntent.getActivity(context, 701, openIntent, flags)
    views.setOnClickPendingIntent(R.id.widgetRoot, openPending)
    views.setOnClickPendingIntent(R.id.widgetMark, openPending)

    val stopPending = PendingIntent.getBroadcast(
        context,
        702,
        Intent(context, KinetoWidgetProvider::class.java).setAction(KinetoWidgetProvider.ACTION_WIDGET_STOP),
        flags
    )
    val lockPending = PendingIntent.getBroadcast(
        context,
        703,
        Intent(context, KinetoWidgetProvider::class.java).setAction(KinetoWidgetProvider.ACTION_WIDGET_LOCK),
        flags
    )
    val tapIntent = Intent(context, MainActivity::class.java)
        .setAction(MainActivity.ACTION_WIDGET_TAP_SHARE)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    val tapPending = PendingIntent.getActivity(context, 704, tapIntent, flags)
    views.setOnClickPendingIntent(R.id.widgetStop, stopPending)
    views.setOnClickPendingIntent(R.id.widgetLock, lockPending)
    views.setOnClickPendingIntent(R.id.widgetTap, tapPending)
    views.setContentDescription(
        R.id.widgetStop,
        if (snapshot.privacy) "Stop PC server" else "Stop PC server · $stopLabel"
    )
    views.setContentDescription(R.id.widgetLock, lockLabel + " session")
    views.setContentDescription(R.id.widgetTap, "$tapLabel · share over NFC")
    views.setContentDescription(
        R.id.widgetRoot,
        if (snapshot.privacy) snapshot.privacyText else snapshot.activeLine
    )

    manager.updateAppWidget(widgetId, views)
}

private fun buildSnapshot(context: Context): WidgetSnapshot {
    val incognito = AppPreferences.incognitoMode.value
    val locked = PrivacyControls.isSessionLocked(context)
    val privacy = locked || incognito
    val now = System.currentTimeMillis()
    val armedUntil = KinetoWidgetState.armedUntil(context)
    val sentUntil = KinetoWidgetState.sentUntil(context)
    val sent = now < sentUntil
    val armed = !sent && now < armedUntil
    val serverRunning = TransferQueueRepository.serverRunning.value

    val privacyText = when {
        locked && incognito -> "Locked · Incognito — details hidden"
        locked -> "Session locked — open Kineto to unlock"
        else -> "Incognito — files, bytes and history hidden"
    }
    val subtitle = when {
        locked && incognito -> "Locked · Incognito"
        locked -> "Session locked"
        incognito -> "Incognito mode"
        serverRunning -> "PC server on"
        else -> "PC server off"
    }

    // No file name, byte count or history text is read into the snapshot while private.
    val active = if (privacy) null else activeTransfer()
    val recent = if (privacy) emptyList() else recentTransfers()

    val activeLine = when {
        privacy -> privacyText
        sent -> "Sent"
        active != null -> active.line
        armed -> {
            val remaining = ((armedUntil - now + 999L) / 1000L).coerceIn(1L, 15L)
            "Waiting... ${remaining}s"
        }
        recent.isNotEmpty() -> "Recent: ${recent.first()}"
        else -> "Ready to share"
    }
    val recentLine = when {
        privacy -> privacyText
        recent.isNotEmpty() -> "Recent: ${recent.first()}"
        else -> "No recent transfers"
    }
    val idleLine = if (privacy) privacyText else "Ready to share"
    val stateIndex = when {
        privacy -> 0
        sent || active != null || armed -> 1
        recent.isNotEmpty() -> 2
        else -> 3
    }
    val showPulse = !privacy && (serverRunning || active != null || armed || sent)
    val pulseAlpha = if (active != null || armed) {
        if ((now / 800L) % 2L == 0L) 1.0f else 0.35f
    } else {
        0.85f
    }
    return WidgetSnapshot(
        privacy = privacy,
        locked = locked,
        incognito = incognito,
        subtitle = subtitle,
        privacyText = privacyText,
        active = active,
        recent = recent,
        sent = sent,
        armed = armed,
        stateIndex = stateIndex,
        activeLine = activeLine,
        recentLine = recentLine,
        idleLine = idleLine,
        showPulse = showPulse,
        pulseAlpha = pulseAlpha
    )
}

private fun activeTransfer(): ActiveSnapshot? {
    val item = TransferQueueRepository.queue.value.firstOrNull {
        QueuedItem.isActive(it.status)
    }
    if (item != null) {
        val total = item.sizeBytes.coerceAtLeast(0L)
        val done = if (total > 0L) {
            item.bytesTransferred.coerceIn(0L, total)
        } else {
            item.bytesTransferred.coerceAtLeast(0L)
        }
        val percent = if (total > 0L) ((done * 100L) / total).toInt().coerceIn(0, 100) else 0
        val status = when (item.status) {
            QueuedItem.STATUS_SENDING -> "Sending"
            QueuedItem.STATUS_DOWNLOADING, QueuedItem.STATUS_RECEIVING -> "Receiving"
            else -> "Transferring"
        }
        val line = if (total > 0L) "$status ${item.fileName} · $percent%" else "$status ${item.fileName}"
        val meta = buildString {
            append(TransferFormat.bytes(done))
            append(" / ")
            append(TransferFormat.bytes(total, "unknown size"))
            if (total > 0L) append(" · $percent%")
            if (item.speedBps > 0L) append(" · ${TransferFormat.perSecond(item.speedBps)}")
            if (item.etaSeconds > 0L) append(" · ETA ${TransferFormat.eta(item.etaSeconds)}")
        }
        return ActiveSnapshot(percent, line, meta)
    }

    val nearby = NearbyTransferManager.transfers.value.firstOrNull {
        it.state == NearbyTransferManager.State.ACTIVE && !it.incognito
    } ?: return null
    val total = nearby.totalBytes.coerceAtLeast(0L)
    val done = if (total > 0L) {
        nearby.bytesTransferred.coerceIn(0L, total)
    } else {
        nearby.bytesTransferred.coerceAtLeast(0L)
    }
    val percent = if (total > 0L) ((done * 100L) / total).toInt().coerceIn(0, 100) else 0
    val status = if (nearby.direction == NearbyTransferManager.Direction.SEND) "Sending" else "Receiving"
    val line = if (total > 0L) "$status ${nearby.fileName} · $percent%" else "$status ${nearby.fileName}"
    val meta = buildString {
        append(TransferFormat.bytes(done))
        append(" / ")
        append(TransferFormat.bytes(total, "unknown size"))
        if (total > 0L) append(" · $percent%")
        if (nearby.speedBps > 0L) append(" · ${TransferFormat.perSecond(nearby.speedBps)}")
        if (nearby.etaSeconds > 0L) append(" · ETA ${TransferFormat.eta(nearby.etaSeconds)}")
    }
    return ActiveSnapshot(percent, line, meta)
}

private fun recentTransfers(): List<String> {
    val history = HistoryStore.entries.value.take(3).map { entry ->
        "${entry.name} · ${statusWord(entry.status)} · ${TransferFormat.bytes(entry.sizeBytes)}"
    }
    if (history.isNotEmpty()) return history
    return NearbyTransferManager.transfers.value
        .filter { it.state != NearbyTransferManager.State.ACTIVE && !it.incognito }
        .takeLast(3)
        .reversed()
        .map { transfer ->
            val state = if (transfer.state == NearbyTransferManager.State.DONE) "Done" else "Failed"
            "${transfer.fileName} · $state · ${TransferFormat.bytes(transfer.totalBytes)}"
        }
}

private fun statusWord(status: String): String = when (status) {
    QueuedItem.STATUS_COMPLETED -> "Done"
    QueuedItem.STATUS_SENT -> "Sent"
    QueuedItem.STATUS_RECEIVED -> "Received"
    QueuedItem.STATUS_FAILED -> "Failed"
    QueuedItem.STATUS_SENDING -> "Sending"
    QueuedItem.STATUS_DOWNLOADING, QueuedItem.STATUS_RECEIVING -> "Receiving"
    else -> "Queued"
}
