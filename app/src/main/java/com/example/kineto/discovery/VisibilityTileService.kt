package com.example.kineto.discovery

import android.Manifest
import android.app.PendingIntent
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.content.ContextCompat
import com.example.kineto.MainActivity
import com.example.kineto.R
import com.example.kineto.nearby.NearbyTransferManager
import com.example.kineto.nearby.NearbyTransferService
import com.example.kineto.nfc.NfcTapHandshakeManager
import java.util.function.Consumer

/**
 * Quick Settings tile that turns "receiving" on or off without opening the app, so
 * Kineto sits next to Wi-Fi and Bluetooth in the shade.
 *
 * Turning it on advertises this phone to nearby Kineto devices (the same state as the
 * "Visible to nearby phones" switch on the Nearby tab). Wi-Fi is the default radio for
 * phone-to-phone sharing, so the tile only opens the app when the user needs to enable
 * Wi-Fi, or Bluetooth and Nearby permissions as a fallback.
 */
class VisibilityTileService : TileService() {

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

        if (NearbyTransferManager.isAdvertising.value) {
            NearbyTransferManager.setVisible(context, false)
            NearbyTransferService.stop(context)
            NearbyTransferManager.showMessage("Receiving is off.")
        } else {
            if (!hasNearbyPermissions() || !canEnableNearbyFromTile()) {
                openApp()
                return
            }
            NearbyTransferService.start(context)
            NearbyTransferManager.setVisible(context, true)
        }
        syncTile()
    }

    /**
     * Wi-Fi is the default radio. If Wi-Fi is on, the tile may start Nearby receiving
     * immediately because Nearby can use Wi-Fi too. If Wi-Fi is off, the tile still
     * works, but only if Bluetooth is already on; otherwise it opens the app so the user
     * can choose to turn Wi-Fi on or enable Bluetooth and Nearby permissions.
     */
    private fun canEnableNearbyFromTile(): Boolean {
        val wifiOn = wifiOn()
        if (wifiOn) return true
        return bluetoothEnabled()
    }

    private fun wifiOn(): Boolean {
        val manager = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = manager.activeNetwork
        if (network == null) return false
        val caps = manager.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            || caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

        private fun syncTile() {
        val tile = qsTile ?: return
        val receiving = NearbyTransferManager.isAdvertising.value
        tile.state = if (receiving) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val radio = when {
                !receiving -> "Off"
                NfcTapHandshakeManager.isEnabled(this) -> "NFC"
                wifiOn() -> "Wi-Fi first"
                else -> "nearby"
            }
            tile.subtitle = "Receiving · $radio"
        }
        tile.updateTile()
    }

    private fun hasNearbyPermissions(): Boolean {
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            needed += Manifest.permission.NEARBY_WIFI_DEVICES
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            needed += Manifest.permission.BLUETOOTH_ADVERTISE
            needed += Manifest.permission.BLUETOOTH_CONNECT
        }
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
            needed += Manifest.permission.ACCESS_FINE_LOCATION
        }
        return needed.all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }
    }

    @Suppress("DEPRECATION")
    private fun bluetoothEnabled(): Boolean = runCatching {
        val manager = getSystemService(Context.BLUETOOTH_SERVICE) as? android.bluetooth.BluetoothManager
        manager?.adapter?.isEnabled
    }.getOrNull() ?: false

    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pending = PendingIntent.getActivity(
                this,
                0,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            startActivityAndCollapse(pending)
        } else {
            startActivityAndCollapse(intent)
        }
    }

    companion object {
        /**
         * Asks the system to put the tile into the Quick Settings panel. Android 13+ shows
         * a small confirmation dialog; older releases have no public API for this, so the
         * caller should tell the user to add it from the panel's edit screen.
         */
        fun requestAdd(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
            val manager = context.getSystemService(StatusBarManager::class.java) ?: return
            runCatching {
                manager.requestAddTileService(
                    ComponentName(context, VisibilityTileService::class.java),
                    "Kineto",
                    Icon.createWithResource(context, R.drawable.ic_stat_kineto),
                    context.mainExecutor,
                    Consumer<Int> { }
                )
            }
        }

        fun isAddSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

        /** Asks the system to re-read the tile state after receiving changes in-app. */
        fun requestRefresh(context: Context?) {
            val ctx = context ?: return
            runCatching {
                requestListeningState(ctx, ComponentName(ctx, VisibilityTileService::class.java))
            }
        }
    }
}
