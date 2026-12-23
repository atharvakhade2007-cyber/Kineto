package com.example.kineto.network

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.util.Log
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Detects the phone's IPv4 address, preferring USB tethering interfaces
 * (rndis0, usb0, ncm0) over regular Wi-Fi / LAN interfaces.
 */
class NetworkMonitor(private val context: Context) {

    data class ConnectionStatus(
        val isConnected: Boolean = false,
        val isUsbTethering: Boolean = false,
        val ipAddress: String? = null,
        val interfaceName: String? = null,
        /** Address for NFC/QR phone-to-phone payloads: Wi-Fi first, USB tether last. */
        val peerIpAddress: String? = null
    )

    private companion object {
        const val TAG = "NetworkMonitor"
        val USB_INTERFACE_HINTS = listOf("rndis", "usb", "ncm")
        val WIFI_INTERFACE_HINTS = listOf("wlan", "ap", "swlan", "softap", "p2p")
        val ETHERNET_INTERFACE_HINTS = listOf("eth")
        val CELLULAR_INTERFACE_HINTS = listOf("rmnet", "ccmni", "pdp", "seth", "wwan")
        val VPN_INTERFACE_HINTS = listOf("tun", "tap", "ppp", "wg")
    }

    /** Prefer the normal station LAN interface over hotspot and P2P interfaces. */
    private fun interfaceRank(rawName: String): Int {
        val name = rawName.lowercase()
        return when {
            USB_INTERFACE_HINTS.any { name.contains(it) } -> 0
            ETHERNET_INTERFACE_HINTS.any { name.contains(it) } -> 1
            name.contains("wlan") && !name.contains("swlan") && !name.contains("p2p") -> 1
            name.contains("swlan") || name.contains("softap") || name.startsWith("ap") -> 2
            name.contains("p2p") -> 3
            WIFI_INTERFACE_HINTS.any { name.contains(it) } -> 4
            else -> 5
        }
    }

    /** Reads the current connection state. Safe to call repeatedly. */
    fun currentStatus(): ConnectionStatus {
        var tetherInterface: String? = null
        var tetherIp: String? = null
        var wifiInterface: String? = null
        var wifiIp: String? = null
        var ethernetInterface: String? = null
        var ethernetIp: String? = null
        var otherInterface: String? = null
        var otherIp: String? = null

        try {
            // Sort by name so the pick is stable when Wi-Fi and hotspot interfaces
            // are both up and the OS lists them in a different order.
            val interfaces = NetworkInterface.getNetworkInterfaces()
                ?.toList()
                .orEmpty()
                .sortedWith(compareBy({ interfaceRank(it.name) }, { it.name.lowercase() }))
            for (iface in interfaces) {
                if (!iface.isUp || iface.isLoopback) continue
                val name = iface.name.lowercase()
                val addresses = iface.inetAddresses.toList().filterIsInstance<Inet4Address>()
                // Prefer the private LAN ranges (192.168/16, 10/8, 172.16/12), the
                // only ones a PC on the same Wi-Fi or hotspot can open.
                val ipv4 = (addresses.firstOrNull {
                    !it.isLoopbackAddress && !it.isLinkLocalAddress && it.isSiteLocalAddress
                } ?: addresses.firstOrNull {
                    !it.isLoopbackAddress && !it.isLinkLocalAddress
                })?.hostAddress ?: continue

                when {
                    USB_INTERFACE_HINTS.any { name.contains(it) } -> {
                        if (tetherIp == null) {
                            tetherIp = ipv4
                            tetherInterface = name
                        }
                    }

                    CELLULAR_INTERFACE_HINTS.any { name.contains(it) } -> Unit
                    VPN_INTERFACE_HINTS.any { name.contains(it) } -> Unit

                    WIFI_INTERFACE_HINTS.any { name.contains(it) } -> {
                        if (wifiIp == null) {
                            wifiIp = ipv4
                            wifiInterface = name
                        }
                    }

                    ETHERNET_INTERFACE_HINTS.any { name.contains(it) } -> {
                        if (ethernetIp == null) {
                            ethernetIp = ipv4
                            ethernetInterface = name
                        }
                    }

                    else -> {
                        if (otherIp == null) {
                            otherIp = ipv4
                            otherInterface = name
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not enumerate network interfaces", e)
        }

        // A cellular or VPN address is not reachable from the PC, even though the phone
        // has an IP. Only a LAN/USB-tether address can host the browser URL.
        val ip = tetherIp ?: wifiIp ?: ethernetIp ?: otherIp
        val interfaceName = when {
            tetherIp != null -> tetherInterface
            wifiIp != null -> wifiInterface
            ethernetIp != null -> ethernetInterface
            else -> otherInterface
        }
        return ConnectionStatus(
            isConnected = ip != null,
            isUsbTethering = tetherIp != null,
            ipAddress = ip,
            interfaceName = interfaceName,
            // Phones on the same Wi-Fi or hotspot reach wifiIp directly. USB tether is
            // only reachable from the tethered PC, so keep it as the last choice here.
            peerIpAddress = wifiIp ?: ethernetIp ?: tetherIp ?: otherIp
        )
    }

    /** True when Wi-Fi, hotspot or USB tethering gives this phone a LAN address. */
    fun hasLanAddress(): Boolean {
        val status = currentStatus()
        if (status.ipAddress == null) return false
        val name = status.interfaceName?.lowercase().orEmpty()
        return status.isUsbTethering ||
            WIFI_INTERFACE_HINTS.any { name.contains(it) } ||
            ETHERNET_INTERFACE_HINTS.any { name.contains(it) }
    }

    /** True when the LAN address comes from a hotspot or USB tethering. */
    fun isHotspot(): Boolean {
        val status = currentStatus()
        if (status.ipAddress == null) return false
        val name = status.interfaceName?.lowercase().orEmpty()
        return status.isUsbTethering ||
            name.startsWith("ap") ||
            name.contains("swlan") ||
            name.contains("softap") ||
            (name.startsWith("wlan") && name != "wlan0")
    }

    /**
     * True when the PC link rides on a network that is not the home LAN or USB
     * tether: a hotspot AP interface or an unknown interface. The UI uses this to
     * show a quiet "untrusted network" indicator and a one-tap guest revoke.
     */
    fun isUntrustedNetwork(): Boolean {
        val status = currentStatus()
        val ip = status.ipAddress ?: return false
        val name = status.interfaceName?.lowercase().orEmpty()
        if (ip.isBlank()) return false
        if (status.isUsbTethering) return false
        val hotspotAp = name.startsWith("ap") || name.contains("swlan") || name.contains("softap")
        if (hotspotAp) return true
        val wifi = WIFI_INTERFACE_HINTS.any { name.contains(it) }
        val ethernet = ETHERNET_INTERFACE_HINTS.any { name.contains(it) }
        return !wifi && !ethernet
    }

    /** Opens the tethering / wireless settings screen, with fallbacks. */
    fun openTetheringSettings() {
        val candidates = listOf(
            Intent(Settings.ACTION_WIRELESS_SETTINGS),
            Intent(Settings.ACTION_SETTINGS),
            Intent("android.settings.TETHER_SETTINGS")
        )
        for (intent in candidates) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(intent)
                return
            } catch (_: Exception) {
                // try the next candidate
            }
        }
        // Last resort: dialer-style settings deep link
        try {
            context.startActivity(
                Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (e: Exception) {
            Log.e(TAG, "Could not open settings", e)
        }
    }
}
