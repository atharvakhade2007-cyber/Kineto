package com.example.kineto.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.SystemClock

/**
 * Small persisted state for the widget's Tap countdown and brief Sent feedback.
 * No file names, sizes or PIN values are ever stored here.
 */
object KinetoWidgetState {

    private const val PREFS = "kineto_widget_state"
    private const val KEY_ARMED_UNTIL = "tap_armed_until"
    private const val KEY_SENT_UNTIL = "tap_sent_until"
    const val TAP_WINDOW_MS = 15_000L
    const val SENT_WINDOW_MS = 1_500L
    private const val RESET_REQUEST_CODE = 901

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun armedUntil(context: Context): Long = prefs(context).getLong(KEY_ARMED_UNTIL, 0L)

    fun sentUntil(context: Context): Long = prefs(context).getLong(KEY_SENT_UNTIL, 0L)

    fun markTapArmed(context: Context) {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        prefs(app).edit()
            .putLong(KEY_ARMED_UNTIL, now + TAP_WINDOW_MS)
            .putLong(KEY_SENT_UNTIL, 0L)
            .apply()
        scheduleReset(app)
        KinetoWidgetProvider.requestUpdate(app, immediate = true)
    }

    /** A real tap connection starts a transfer, so the Waiting state ends at once. */
    fun markTapStarted(context: Context) {
        clearTap(context)
    }

    fun clearTap(context: Context) {
        val app = context.applicationContext
        prefs(app).edit()
            .putLong(KEY_ARMED_UNTIL, 0L)
            .putLong(KEY_SENT_UNTIL, 0L)
            .apply()
        KinetoWidgetProvider.requestUpdate(app, immediate = true)
    }

    fun markTapSent(context: Context) {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        prefs(app).edit()
            .putLong(KEY_ARMED_UNTIL, 0L)
            .putLong(KEY_SENT_UNTIL, now + SENT_WINDOW_MS)
            .apply()
        KinetoWidgetProvider.requestUpdate(app, immediate = true)
    }

    /** Drops expired timestamps without scheduling another update. */
    fun clearExpired(context: Context) {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        val stored = prefs(app)
        val armed = stored.getLong(KEY_ARMED_UNTIL, 0L)
        val sent = stored.getLong(KEY_SENT_UNTIL, 0L)
        if ((armed in 1L..now) || (sent in 1L..now)) {
            stored.edit()
                .putLong(KEY_ARMED_UNTIL, if (armed > now) armed else 0L)
                .putLong(KEY_SENT_UNTIL, if (sent > now) sent else 0L)
                .apply()
        }
    }

    private fun scheduleReset(context: Context) {
        val app = context.applicationContext
        val alarm = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val intent = Intent(app, KinetoWidgetProvider::class.java)
            .setAction(KinetoWidgetProvider.ACTION_WIDGET_TAP_RESET)
        val pending = PendingIntent.getBroadcast(
            app,
            RESET_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        runCatching {
            alarm.setWindow(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + TAP_WINDOW_MS,
                400L,
                pending
            )
        }
    }
}
