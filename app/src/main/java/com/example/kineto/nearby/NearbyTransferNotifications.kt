package com.example.kineto.nearby

import com.example.kineto.service.KinetoServerService
import com.example.kineto.discovery.VisibilityTileService
import com.example.kineto.widget.KinetoWidgetProvider

/** Refreshes the notification, tile and widget surfaces shared by every transfer. */
internal object NearbyTransferNotifications {
    fun syncServers() {
        KinetoServerService.resyncNotification()
        NearbyTransferService.resyncNotification()
    }

    fun refreshTile(context: android.content.Context) {
        VisibilityTileService.requestRefresh(context)
    }

    fun refreshWidget(context: android.content.Context, immediate: Boolean = false) {
        KinetoWidgetProvider.requestUpdate(context, immediate)
    }
}
