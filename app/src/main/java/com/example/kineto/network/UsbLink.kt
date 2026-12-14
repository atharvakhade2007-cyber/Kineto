package com.example.kineto.network

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log

/**
 * Reads the USB link state.
 *
 * "Connected" alone is not enough: a wall charger also reports a connected USB port.
 * `configured` is set only after a real host (a PC) negotiated the link, so the server
 * does not start while the phone is on a charger.
 *
 * The two extras and the action name are hidden in the public SDK, so they are written
 * out here instead of taken from UsbManager.
 */
object UsbLink {

    private const val TAG = "UsbLink"

    const val ACTION_USB_STATE = "android.hardware.usb.action.USB_STATE"
    private const val EXTRA_CONNECTED = "connected"
    private const val EXTRA_CONFIGURED = "configured"

    fun isConnected(context: Context): Boolean {
        val raw: Intent? = try {
            context.registerReceiver(null, IntentFilter(ACTION_USB_STATE))
        } catch (e: Exception) {
            Log.w(TAG, "Could not read the USB state", e)
            null
        }
        val state = raw ?: return false
        val connected = state.getBooleanExtra(EXTRA_CONNECTED, false)
        // Some builds do not send "configured" at all. Treat a missing extra as a host
        // link rather than blocking the server on those phones.
        val hasConfigured = state.hasExtra(EXTRA_CONFIGURED)
        val configured = state.getBooleanExtra(EXTRA_CONFIGURED, false)
        return connected && (!hasConfigured || configured)
    }
}
