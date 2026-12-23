package com.example.kineto.service

import android.content.Context
import com.example.kineto.discovery.ServerTileService
import com.example.kineto.discovery.VisibilityTileService
import com.example.kineto.nearby.NearbyTransferManager
import com.example.kineto.nearby.NearbyTransferService
import com.example.kineto.network.LanInbox
import com.example.kineto.network.NetworkMonitor
import com.example.kineto.prefs.AppPreferences
import com.example.kineto.repository.TransferQueueRepository
import com.example.kineto.transfer.TransferSession
import com.example.kineto.widget.KinetoWidgetProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Non-destructive Universal Refresh.
 *
 * It re-checks the LAN/USB address, rebinds Ktor only when the address set changed,
 * re-advertises discovery, reconciles transfer rows with real files, re-syncs the
 * single-owner notifications and reloads settings without writing or wiping prefs.
 * When a transfer is active it asks first, then stops that transfer cleanly.
 */
object UniversalRefresh {

    data class Outcome(
        val ok: Boolean,
        val needsConfirm: Boolean,
        val message: String
    )

    private const val CANCEL_WAIT_MS = 2_000L

    /** True when a transfer, send thread or accepted offer is still live. */
    fun hasActiveWork(): Boolean {
        val nearbyBusy = NearbyTransferManager.session.value?.let { session ->
            session.phase == TransferSession.Phase.HANDSHAKING ||
                session.phase == TransferSession.Phase.FLOWING
        } == true || NearbyTransferManager.transfers.value.any {
            it.state == NearbyTransferManager.State.ACTIVE
        }
        return nearbyBusy ||
            NearbyTransferManager.hasActiveWork() ||
            KinetoServerService.hasActiveWork() ||
            LanInbox.hasActiveOffers()
    }

    suspend fun run(context: Context, confirmed: Boolean = false): Outcome {
        val app = context.applicationContext
        if (hasActiveWork() && !confirmed) {
            return Outcome(
                ok = false,
                needsConfirm = true,
                message = "A transfer or waiting offer is active. Refresh can stop it. " +
                    "Wait until it finishes, or continue."
            )
        }
        if (hasActiveWork() && confirmed) {
            NearbyTransferManager.cancelActive()
            KinetoServerService.cancelActiveTransfer(app)
            val deadline = System.currentTimeMillis() + CANCEL_WAIT_MS
            while (hasActiveWork() && System.currentTimeMillis() < deadline) {
                delay(100L)
            }
            if (hasActiveWork()) {
                return Outcome(
                    ok = false,
                    needsConfirm = false,
                    message = "The active transfer is still stopping. Try Refresh again in a moment."
                )
            }
        }
        return withContext(Dispatchers.IO) {
            // Reload settings without writing, removing or resetting any preference.
            AppPreferences.reload(app)
            // Re-check LAN/USB IP. Ktor binds 0.0.0.0, so rebind only when the address
            // set changed (new certificate, new listening port if needed).
            val status = NetworkMonitor(app).currentStatus()
            val rebound = KinetoServerService.refreshNetworkBinding()
            // Re-advertise discovery with the live port and name.
            NearbyTransferManager.refreshDiscovery(app)
            // Reconcile transfer rows and temp files with the real files on disk.
            val queueFixed = TransferQueueRepository.reconcileWithFiles(app)
            val videoFixed = VideoTransferCoordinator.reconcile(app)
            val nearbyFixed = NearbyTransferManager.reconcileSavedFiles(app)
            // Re-sync the single-owner notifications.
            KinetoServerService.resyncNotification()
            NearbyTransferService.resyncNotification()
            // Tiles and widget show the fresh address and state.
            ServerTileService.requestRefresh(app)
            VisibilityTileService.requestRefresh(app)
            KinetoWidgetProvider.requestUpdate(app, immediate = true)
            val ip = status.ipAddress ?: "no LAN/USB address"
            val fixed = queueFixed + videoFixed + nearbyFixed
            val message = buildString {
                append("Refreshed. IP $ip")
                if (LanInbox.serverListening) append(" · port ${LanInbox.activePort}")
                append(if (rebound) " · server rebound" else " · server address unchanged")
                append(if (fixed > 0) " · $fixed file record(s) updated" else " · files match")
                append(" · settings reloaded")
            }
            Outcome(ok = true, needsConfirm = false, message = message)
        }
    }
}
