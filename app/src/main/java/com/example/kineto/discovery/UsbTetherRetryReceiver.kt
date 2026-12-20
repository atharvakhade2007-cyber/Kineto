package com.example.kineto.discovery

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.kineto.network.UsbLink
import com.example.kineto.service.KinetoServerService

/**
 * Handles the "Retry wired server" action on the USB tethering prompt.
 * It starts the wired server only when a USB/RNDIS interface is up.
 */
class UsbTetherRetryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val app = context.applicationContext
        if (UsbLink.isUsbTethering(app)) {
            KinetoServerService.clearUsbTetherPrompt(app)
            KinetoServerService.startPc(app)
        } else {
            KinetoServerService.notifyUsbTetherPrompt(app, force = true)
        }
    }
}
