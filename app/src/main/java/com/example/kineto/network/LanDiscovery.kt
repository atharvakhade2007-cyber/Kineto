package com.example.kineto.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.ArrayDeque
import java.util.UUID

/** One Kineto phone found on the local network. */
data class LanPeer(
    val id: String,
    val name: String,
    val host: String,
    val port: Int
)

/**
 * Finds Kineto phones on the same Wi-Fi with mDNS, the way LocalSend does.
 *
 * No Bluetooth and no Google Play services: the service record carries the display name
 * and the port of the phone's own server, so the sender can POST straight to it.
 */
object LanDiscovery {

    private const val TAG = "LanDiscovery"
    private const val SERVICE_TYPE = "_kineto._tcp."

    /** Port of the embedded Ktor server, shared by the PC page and phone-to-phone. */
    const val LAN_PORT = 8080

    /** Random ID for this app run. Each phone has its own ID, even with the same name. */
    val instanceId: String = UUID.randomUUID().toString()

    /**
     * IPv4 addresses of every local interface (Wi-Fi, hotspot, USB).
     * Used to drop our own discovery records before they show as peers.
     */
    fun getLocalIpAddresses(): Set<String> {
        val result = HashSet<String>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return result
            for (iface in interfaces) {
                if (!iface.isUp || iface.isLoopback) continue
                for (address in iface.inetAddresses) {
                    if (address is Inet4Address && !address.isLoopbackAddress) {
                        address.hostAddress?.let { result.add(it) }
                    }
                }
            }
        } catch (e: Exception) {
            Log.d(TAG, "Could not read local addresses", e)
        }
        return result
    }

    /** True when this peer record belongs to this phone. */
    fun isSelfPeer(id: String?, host: String?): Boolean {
        if (id != null && id == instanceId) return true
        val address = host?.trim().orEmpty()
        if (address.isEmpty()) return false
        if (address == "127.0.0.1" || address == "localhost") return true
        return getLocalIpAddresses().contains(address)
    }

    private var advertiser: NsdManager.RegistrationListener? = null
    private var advertiserNsd: NsdManager? = null

    private var discoverer: NsdManager.DiscoveryListener? = null
    private var discovererNsd: NsdManager? = null
    private var onPeerRef: ((LanPeer) -> Unit)? = null
    private var onLostRef: ((String) -> Unit)? = null

    private val resolveQueue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false

    fun advertise(context: Context, deviceName: String, port: Int = LAN_PORT) {
        val nsd = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
            ?: return
        stopAdvertising()
        val info = NsdServiceInfo().apply {
            serviceName = "Kineto-" + deviceName.take(20).replace(Regex("[^A-Za-z0-9-]"), "-")
            serviceType = SERVICE_TYPE
            setPort(port)
            runCatching { setAttribute("name", deviceName) }
            runCatching { setAttribute("id", instanceId) }
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {
                Log.d(TAG, "Advertising as ${info.serviceName}")
            }

            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "Could not advertise: $errorCode")
            }

            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
        }
        try {
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
            advertiser = listener
            advertiserNsd = nsd
        } catch (e: Exception) {
            Log.w(TAG, "Could not advertise", e)
        }
    }

    fun stopAdvertising() {
        val listener = advertiser ?: return
        advertiser = null
        try {
            advertiserNsd?.unregisterService(listener)
        } catch (e: Exception) {
            Log.d(TAG, "Could not stop advertising", e)
        }
        advertiserNsd = null
    }

    fun discover(
        context: Context,
        onPeer: (LanPeer) -> Unit,
        onLost: (String) -> Unit
    ) {
        val nsd = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
            ?: return
        if (discoverer != null) return
        discovererNsd = nsd
        onPeerRef = onPeer
        onLostRef = onLost
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "Could not start discovery: $errorCode")
                stopDiscovery(context)
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit

            override fun onServiceFound(info: NsdServiceInfo) {
                if (info.serviceType?.contains("_kineto") != true) return
                resolveQueue.addLast(info)
                pump()
            }

            override fun onServiceLost(info: NsdServiceInfo) {
                onLostRef?.invoke(info.serviceName)
            }
        }
        try {
            nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
            discoverer = listener
        } catch (e: Exception) {
            Log.w(TAG, "Could not discover", e)
        }
    }

    fun stopDiscovery(context: Context) {
        val listener = discoverer ?: return
        discoverer = null
        resolving = false
        resolveQueue.clear()
        onPeerRef = null
        onLostRef = null
        try {
            discovererNsd?.stopServiceDiscovery(listener)
        } catch (e: Exception) {
            Log.d(TAG, "Could not stop discovery", e)
        }
        discovererNsd = null
    }

    /** NsdManager resolves one service at a time, so finds are taken from a queue. */
    private fun pump() {
        val nsd = discovererNsd ?: return
        if (resolving) return
        val next = resolveQueue.pollFirst() ?: return
        resolving = true
        val listener = object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                resolving = false
                pump()
            }

            override fun onServiceResolved(info: NsdServiceInfo) {
                val address = info.host
                if (address is Inet4Address && info.port > 0) {
                    val advertised = runCatching {
                        info.attributes?.get("name")?.toString(Charsets.UTF_8)
                    }.getOrNull()?.takeIf { it.isNotBlank() }
                    val remoteInstanceId = runCatching {
                        info.attributes?.get("id")?.toString(Charsets.UTF_8)
                    }.getOrNull()?.takeIf { it.isNotBlank() }
                    val host = address.hostAddress.orEmpty()
                    // Drop our own record: same instance ID or one of our own IP addresses.
                    if (isSelfPeer(remoteInstanceId, host)) {
                        Log.d(TAG, "Skipped self record ${info.serviceName}")
                        resolving = false
                        pump()
                        return
                    }
                    val peer = LanPeer(
                        id = remoteInstanceId ?: info.serviceName,
                        name = advertised
                            ?: info.serviceName.removePrefix("Kineto-").ifBlank { "Kineto phone" },
                        host = host,
                        port = info.port
                    )
                    if (peer.host.isNotBlank()) onPeerRef?.invoke(peer)
                }
                resolving = false
                pump()
            }
        }
        try {
            nsd.resolveService(next, listener)
        } catch (e: Exception) {
            Log.d(TAG, "Could not resolve ${next.serviceName}", e)
            resolving = false
        }
    }
}
