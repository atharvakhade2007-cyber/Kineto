package com.example.kineto.network

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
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

    /**
     * True when a USB/RNDIS tethering interface is up. Checks LinkProperties and the
     * TRANSPORT_USB capability first, then falls back to the interface-name scan.
     */
    fun isUsbTethering(context: Context): Boolean {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE)
            as? ConnectivityManager
        if (manager != null) {
            try {
                val network = manager.activeNetwork
                if (network != null) {
                    val caps = manager.getNetworkCapabilities(network)
                    val props = manager.getLinkProperties(network)
                    val name = props?.interfaceName?.lowercase() ?: ""
                    val usbName = name.contains("rndis") || name.contains("usb") || name.contains("ncm")
                    val usbTransport = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        caps?.hasTransport(NetworkCapabilities.TRANSPORT_USB) == true
                    if (usbTransport || usbName) return true
                }
            } catch (e: Exception) {
                Log.w(TAG, "Could not read USB tethering state", e)
            }
        }
        return NetworkMonitor(context).currentStatus().isUsbTethering
    }

    /**
     * True when an Origin header authority matches the request Host header. Wi-Fi LAN
     * and USB tethering both reach the phone at the same address the browser used, so
     * legitimate same-origin and tethered requests pass this check.
     */
    fun sameAuthority(origin: String, hostHeader: String): Boolean {
        val originValue = origin.trim().lowercase()
        val hostValue = hostHeader.trim().lowercase()
        if (originValue.isEmpty() || hostValue.isEmpty()) return false
        return try {
            val uri = java.net.URI(originValue)
            val originHost = uri.host ?: return false
            val originPort = if (uri.port > 0) uri.port else defaultPort(uri.scheme)
            val host = hostValue.substringBefore(':').trim('[', ']')
            val port = hostValue.substringAfter(':', "").toIntOrNull()
                ?: defaultPort("http")
            originHost.trim('[', ']') == host && originPort == port
        } catch (e: Exception) {
            false
        }
    }

    private fun defaultPort(scheme: String?): Int =
        if (scheme?.lowercase() == "https") 443 else 80
}
