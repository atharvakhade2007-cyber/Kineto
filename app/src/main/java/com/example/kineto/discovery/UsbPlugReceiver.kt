package com.example.kineto.discovery

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.kineto.network.UsbLink
import com.example.kineto.service.KinetoServerService

/**
 * Posts or clears the USB tethering prompt when the USB or tethering state changes.
 * This runs from the manifest, so it also works when the app process is not alive.
 * It only posts a notification and never starts a service by itself.
 */
class UsbPlugReceiver : BroadcastReceiver() {

    private companion object {
        const val TAG = "UsbPlugReceiver"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val app = context.applicationContext
        try {
            val usbConnected = UsbLink.isConnected(app)
            val tethering = UsbLink.isUsbTethering(app)
            if (usbConnected && !tethering) {
                KinetoServerService.notifyUsbTetherPrompt(app)
            } else {
                KinetoServerService.clearUsbTetherPrompt(app)
            }
        } catch (e: Exception) {
            Log.w(TAG, "USB state check failed", e)
        }
    }
}
