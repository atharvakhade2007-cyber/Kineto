package com.example.kineto.discovery

import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.example.kineto.R
import com.example.kineto.network.UsbLink
import com.example.kineto.repository.TransferQueueRepository
import com.example.kineto.service.KinetoServerService

/**
 * Quick Settings tile that turns the PC server on or off without opening the app.
 *
 * The subtitle shows the active PC link: LAN on Wi-Fi, or USB tethering on a wired link.
 * This tile only controls the PC link server. The receiving tile only controls
 * phone-to-phone receiving.
 */
class ServerTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        syncTile()
    }

    override fun onDestroy() {
        super.onDestroy()
        syncTile()
    }

    override fun onClick() {
        super.onClick()
        val context = applicationContext
        if (TransferQueueRepository.serverRunning.value) {
            KinetoServerService.stopPc(context)
        } else {
            KinetoServerService.startPc(context)
        }
        syncTile()
    }

    private fun syncTile() {
        val tile = qsTile ?: return
        val running = TransferQueueRepository.serverRunning.value
        tile.state = if (running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "Kineto server"
        tile.icon = Icon.createWithResource(this, R.drawable.ic_stat_kineto)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when {
                !running -> "Off"
                runCatching { UsbLink.isUsbTethering(this) }.getOrDefault(false) ->
                    "USB tethering"
                else -> "LAN"
            }
        }
        tile.updateTile()
    }

    companion object {
        /** Asks the system to re-read the tile state after the server changes. */
        fun requestRefresh(context: Context?) {
            val ctx = context ?: return
            runCatching {
                requestListeningState(ctx, ComponentName(ctx, ServerTileService::class.java))
            }
        }
    }
}
