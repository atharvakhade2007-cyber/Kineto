package com.example.kineto.nearby

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import com.example.kineto.network.LanPeer
import com.example.kineto.network.NetworkMonitor
import com.example.kineto.service.KinetoServerService
import com.example.kineto.prefs.AppPreferences
import com.example.kineto.repository.TransferQueueRepository
import com.example.kineto.transfer.TransferFlowDirection
import kotlinx.coroutines.flow.StateFlow

/**
 * Thin client-side facade over [NearbyTransferManager] so the Phone tab can stay a
 * plain Compose screen. All transfer state lives in the manager, which the foreground
 * service and the UI share.
 */
class NearbyViewModel : ViewModel() {

    val devices: StateFlow<List<NearbyTransferManager.Device>> = NearbyTransferManager.devices
    val lanPeers: StateFlow<List<LanPeer>> = NearbyTransferManager.lanPeers
    val transfers: StateFlow<List<NearbyTransferManager.Transfer>> = NearbyTransferManager.transfers
    val incoming: StateFlow<NearbyTransferManager.IncomingRequest?> = NearbyTransferManager.incoming
    val isAdvertising: StateFlow<Boolean> = NearbyTransferManager.isAdvertising
    /** True while this phone receives over Wi-Fi or hotspot. */
    val lanVisible: StateFlow<Boolean> = NearbyTransferManager.lanVisible
    val isDiscovering: StateFlow<Boolean> = NearbyTransferManager.isDiscovering
    val connectedDevice: StateFlow<String?> = NearbyTransferManager.connectedDevice
    val message: StateFlow<String?> = NearbyTransferManager.message
    val autoAccept: StateFlow<Boolean> = AppPreferences.nearbyAutoAccept
    val displayName: StateFlow<String> = AppPreferences.displayName
    val trustedPeers: StateFlow<List<String>> = AppPreferences.trustedPeers
    val autoHideVisible: StateFlow<Boolean> = AppPreferences.autoHideVisible
    val skipIdenticalFiles: StateFlow<Boolean> = AppPreferences.skipIdenticalFiles
    val recentPeers: StateFlow<List<LanPeer>> = AppPreferences.recentPeers
    val saveTreeUri: StateFlow<String?> = AppPreferences.saveTreeUri
    /** True while the phone serves the PC page, so the Clipboard card can enable its button. */
    val serverRunning: StateFlow<Boolean> = TransferQueueRepository.serverRunning

    fun setVisible(context: Context, visible: Boolean) {
        NearbyTransferManager.setVisible(context, visible)
        if (visible) {
            NearbyTransferService.start(context)
            // The phone's own server is what the other phone uploads into, so it must
            // listen while receiving is on.
            runCatching {
                ContextCompat.startForegroundService(
                    context.applicationContext,
                    Intent(context.applicationContext, KinetoServerService::class.java)
                        .setAction(KinetoServerService.ACTION_START)
                )
            }
            NearbyTransferManager.startLanAdvertising(context)
        } else {
            NearbyTransferManager.stopLanAdvertising()
            if (NearbyTransferManager.transfers.value.none {
                    it.state == NearbyTransferManager.State.ACTIVE
                }
            ) {
                NearbyTransferService.stop(context)
            }
        }
    }

    /** Wi-Fi-first visibility: receive over the local network, with no Bluetooth check. */
    fun setVisibleOnLan(context: Context) {
        NearbyTransferService.start(context)
        // The phone's own server is what the other phone uploads into, so it must
        // listen while receiving is on.
        runCatching {
            ContextCompat.startForegroundService(
                context.applicationContext,
                Intent(context.applicationContext, KinetoServerService::class.java)
                    .setAction(KinetoServerService.ACTION_START)
            )
        }
        NearbyTransferManager.startLanVisibility(context)
    }

    fun startSearch(context: Context) {
        val lan = runCatching {
            NetworkMonitor(context.applicationContext).hasLanAddress()
        }.getOrDefault(false)
        if (lan) {
            // Wi-Fi peers only: no Bluetooth involvement.
            NearbyTransferManager.startLanDiscovery(context)
        } else {
            NearbyTransferManager.startDiscovery(context)
            NearbyTransferManager.startLanDiscovery(context)
        }
    }

    fun stopSearch() {
        NearbyTransferManager.stopDiscovery()
        NearbyTransferManager.stopLanDiscovery()
    }

    /** Wi-Fi first: send to a phone found with mDNS, no Bluetooth involved. */
    fun sendToLan(
        context: Context,
        peer: LanPeer,
        uris: List<Uri>,
        direction: TransferFlowDirection = TransferFlowDirection.Default
    ) {
        NearbyTransferService.start(context)
        NearbyTransferManager.sendOverLan(context, peer, uris, direction)
    }

    fun sendTo(
        context: Context,
        device: NearbyTransferManager.Device,
        uris: List<Uri>,
        direction: TransferFlowDirection = TransferFlowDirection.Default
    ) {
        NearbyTransferService.start(context)
        NearbyTransferManager.connectAndSend(context, device, uris, direction)
    }

    /** Continues a transfer that was started by touching the two phones together. */
    fun connectFromTap(
        context: Context,
        advertisedName: String,
        direction: TransferFlowDirection,
        uris: List<Uri> = emptyList()
    ) {
        NearbyTransferService.start(context)
        NearbyTransferManager.connectFromTap(context, advertisedName, direction, uris)
    }

    fun accept(context: Context, request: NearbyTransferManager.IncomingRequest) {
        NearbyTransferManager.accept(context, request)
    }

    fun reject(context: Context, request: NearbyTransferManager.IncomingRequest) {
        NearbyTransferManager.reject(context, request)
    }

    fun disconnect() {
        NearbyTransferManager.disconnect()
    }

    fun setAutoAccept(context: Context, enabled: Boolean) {
        AppPreferences.setNearbyAutoAccept(context, enabled)
    }

    fun renameSelf(context: Context, name: String) {
        AppPreferences.setDisplayName(context, name)
        NearbyTransferManager.onLocalNameChanged(context)
    }

    fun setAutoHideVisible(context: Context, enabled: Boolean) {
        AppPreferences.setAutoHideVisible(context, enabled)
    }

    fun setSkipIdenticalFiles(context: Context, enabled: Boolean) {
        AppPreferences.setSkipIdenticalFiles(context, enabled)
    }

    /** Drops finished rows from the Recent list; active transfers stay. */
    fun clearHistory() {
        NearbyTransferManager.clearTransfers()
    }

    /** Stops the transfer in progress. */
    fun cancelActive() {
        NearbyTransferManager.cancelActive()
    }

    /** Tries a failed send again. */
    fun retry(context: Context, transfer: NearbyTransferManager.Transfer) {
        NearbyTransferManager.retry(context, transfer)
    }

    fun forgetRecentPeers(context: Context) {
        AppPreferences.forgetRecentPeers(context)
    }

    fun setSaveTree(context: Context, uri: Uri?) {
        AppPreferences.setSaveTree(context, uri)
    }

    fun forgetTrustedPeers(context: Context) {
        AppPreferences.forgetTrustedPeers(context)
    }

    fun showMessage(text: String) {
        NearbyTransferManager.showMessage(text)
    }

    fun clearMessage() {
        NearbyTransferManager.clearMessage()
    }
}
