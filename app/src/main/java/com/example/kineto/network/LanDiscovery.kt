package com.example.kineto.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import com.example.kineto.prefs.AppPreferences
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.InterfaceAddress
import java.net.NetworkInterface
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** One Kineto phone found on the local network. */
data class LanPeer(
    val id: String,
    val name: String,
    val host: String,
    val port: Int
)

/**
 * Finds Kineto phones on the same Wi-Fi or hotspot.
 *
 * Two paths run together so discovery works on routers and on hotspot bridges:
 * 1. mDNS (NSD) advertises and resolves the Kineto service.
 * 2. A UDP beacon goes to every active subnet broadcast, 255.255.255.255 and the
 *    subnet's .1 gateway. A phone that gets a valid beacon replies by unicast to the
 *    sender, so phones find each other even when broadcasts are dropped.
 */
object LanDiscovery {

    private const val TAG = "LanDiscovery"
    private const val SERVICE_TYPE = "_kineto._tcp."

    /** Fixed UDP port for discovery beacons and unicast replies. */
    const val DISCOVERY_PORT = 47852
    private const val BEACON_INTERVAL_MS = 1500L
    private const val PEER_TIMEOUT_MS = 6000L
    private const val REPLY_MIN_INTERVAL_MS = 750L
    private const val BEACON_APP = "kineto"

    /** Active port of the embedded Ktor server, shared by PC and phone-to-phone. */
    val LAN_PORT: Int get() = LanInbox.activePort

    /**
     * Persistent ID for this phone, stored in [AppPreferences] so "Always trust" on the
     * other phone survives an app restart. Falls back to a random id before first load.
     */
    private val fallbackInstanceId: String = UUID.randomUUID().toString()

    @Volatile
    private var savedInstanceId: String? = null

    val instanceId: String get() = savedInstanceId ?: fallbackInstanceId

    /** Loads the persistent id from preferences once a Context is available. */
    fun ensureInstanceId(context: Context) {
        if (savedInstanceId == null) {
            savedInstanceId = AppPreferences.instanceId(context.applicationContext)
        }
    }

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

    /**
     * True when this peer record belongs to this phone.
     *
     * Only an exact instance-ID match or an exact local IPv4 match counts. Never filter
     * by subnet, prefix or device model name, so every other Kineto phone stays visible.
     */
    fun isSelfPeer(id: String?, host: String?): Boolean {
        if (id != null && id == instanceId) return true
        val address = host?.trim().orEmpty()
        if (address.isEmpty()) return false
        return getLocalIpAddresses().contains(address)
    }

    private var multicastLock: WifiManager.MulticastLock? = null

    /** Android blocks mDNS multicast without this lock on many phones. */
    private fun acquireMulticastLock(context: Context) {
        if (multicastLock?.isHeld == true) return
        try {
            val wifi = context.applicationContext
                .getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
            val lock = wifi.createMulticastLock("kineto_discovery").apply {
                setReferenceCounted(false)
                acquire()
            }
            multicastLock = lock
        } catch (e: Exception) {
            Log.w(TAG, "Could not acquire multicast lock", e)
        }
    }

    private fun releaseMulticastLock() {
        val lock = multicastLock ?: return
        multicastLock = null
        try {
            if (lock.isHeld) lock.release()
        } catch (e: Exception) {
            Log.d(TAG, "Could not release multicast lock", e)
        }
    }

    private fun releaseLockIfIdle() {
        if (advertiser == null && discoverer == null) {
            stopUdp()
            releaseMulticastLock()
        }
    }

    private var appContextRef: Context? = null
    private var beaconName: String = "Android phone"

    // ------------------------------------------------------------- NSD (mDNS)

    private var advertiser: NsdManager.RegistrationListener? = null
    private var advertiserNsd: NsdManager? = null

    private var discoverer: NsdManager.DiscoveryListener? = null
    private var discovererNsd: NsdManager? = null
    private var onPeerRef: ((LanPeer) -> Unit)? = null
    private var onLostRef: ((String) -> Unit)? = null

    private val resolveQueue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false

    /** Invalidates late NSD resolve/lost callbacks from a stopped discovery. */
    @Volatile
    private var discoveryGeneration = 0

    /** NSD advertises a display service name; peers are keyed by their persistent ID. */
    private val nsdServiceToPeerId = ConcurrentHashMap<String, String>()

    private class NsdPeer(val peer: LanPeer)

    private val nsdPeers = ConcurrentHashMap<String, NsdPeer>()

    fun advertise(context: Context, deviceName: String, port: Int = LAN_PORT) {
        // Do not publish a port before the receiver socket is actually bound.
        if (!LanInbox.serverListening) return
        val app = context.applicationContext
        ensureInstanceId(app)
        val nsd = app.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
        stopAdvertising()
        appContextRef = app
        beaconName = deviceName.ifBlank { "Android phone" }
        acquireMulticastLock(app)
        startUdp(app)
        val info = NsdServiceInfo().apply {
            serviceName = "Kineto-" + deviceName.take(20).replace(Regex("[^A-Za-z0-9-]"), "-")
            serviceType = SERVICE_TYPE
            setPort(port)
            runCatching { setAttribute("name", deviceName) }
            runCatching { setAttribute("id", instanceId) }
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {
                Log.d(TAG, "Advertising as ${info.serviceName} on port $port")
            }

            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "Could not advertise: $errorCode")
                if (advertiser === this) {
                    advertiser = null
                    advertiserNsd = null
                    releaseLockIfIdle()
                }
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
            releaseLockIfIdle()
        }
    }

    /** Re-registers mDNS with the current listening port after a port fallback. */
    fun refreshAdvertisement() {
        if (advertiser == null) return
        val context = appContextRef ?: return
        advertise(context, beaconName, LAN_PORT)
    }

    fun stopAdvertising() {
        val listener = advertiser
        advertiser = null
        advertiserNsd = null
        if (listener != null) {
            try {
                appContextRef?.getSystemService(Context.NSD_SERVICE)?.let { service ->
                    (service as? NsdManager)?.unregisterService(listener)
                }
            } catch (e: Exception) {
                Log.d(TAG, "Could not stop advertising", e)
            }
        }
        releaseLockIfIdle()
    }

    fun discover(
        context: Context,
        onPeer: (LanPeer) -> Unit,
        onLost: (String) -> Unit
    ) {
        val app = context.applicationContext
        ensureInstanceId(app)
        val nsd = app.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
        if (discoverer != null) return
        appContextRef = app
        if (beaconName.isBlank() || beaconName == "Android phone") {
            AppPreferences.ensureLoaded(app)
            val custom = AppPreferences.displayName.value
            beaconName = custom.ifBlank {
                Build.MODEL?.trim().orEmpty().ifBlank { "Android phone" }
            }
        }
        acquireMulticastLock(app)
        startUdp(app)
        discovererNsd = nsd
        onPeerRef = onPeer
        onLostRef = onLost
        val generation = ++discoveryGeneration
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "Could not start discovery: $errorCode")
                if (generation == discoveryGeneration) stopDiscovery(app)
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit

            override fun onServiceFound(info: NsdServiceInfo) {
                if (generation != discoveryGeneration) return
                if (info.serviceType?.contains("_kineto") != true) return
                resolveQueue.addLast(info)
                pump()
            }

            override fun onServiceLost(info: NsdServiceInfo) {
                if (generation != discoveryGeneration) return
                val lostId = nsdServiceToPeerId.remove(info.serviceName)
                    ?: (info.attributes?.get("id")?.toString(Charsets.UTF_8))
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                    ?: info.serviceName
                nsdPeers.remove(lostId)
                // Keep the peer while the UDP beacon path still sees it.
                if (udpPeers[lostId] == null) onLostRef?.invoke(lostId)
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
        val listener = discoverer
        discoveryGeneration++
        discoverer = null
        resolving = false
        resolveQueue.clear()
        nsdServiceToPeerId.clear()
        nsdPeers.clear()
        onPeerRef = null
        onLostRef = null
        udpPeers.clear()
        repliedAt.clear()
        if (listener != null) {
            try {
                (appContextRef?.getSystemService(Context.NSD_SERVICE) as? NsdManager)
                    ?.stopServiceDiscovery(listener)
            } catch (e: Exception) {
                Log.d(TAG, "Could not stop discovery", e)
            }
        }
        discovererNsd = null
        releaseLockIfIdle()
    }

    /** NsdManager resolves one service at a time, so finds are taken from a queue. */
    private fun pump() {
        val nsd = discovererNsd ?: return
        if (discoverer == null || resolving) return
        val next = resolveQueue.pollFirst() ?: return
        resolving = true
        val generation = discoveryGeneration
        val listener = object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                if (generation != discoveryGeneration) return
                resolving = false
                pump()
            }

            override fun onServiceResolved(info: NsdServiceInfo) {
                if (generation != discoveryGeneration) return
                val address = info.host
                if (address is Inet4Address && info.port > 0) {
                    val advertised = runCatching {
                        info.attributes?.get("name")?.toString(Charsets.UTF_8)
                    }.getOrNull()?.takeIf { it.isNotBlank() }
                    val remoteInstanceId = runCatching {
                        info.attributes?.get("id")?.toString(Charsets.UTF_8)
                    }.getOrNull()?.takeIf { it.isNotBlank() }
                    // The UDP beacon carries the source address that actually reached us.
                    // Prefer it over an mDNS record that may list an old or secondary IP.
                    val udpPeer = remoteInstanceId?.let { udpPeers[it]?.peer }
                    val host = udpPeer?.host ?: address.hostAddress.orEmpty()
                    val port = udpPeer?.port ?: info.port
                    // Drop our own record: same instance ID or one of our own IP addresses.
                    if (isSelfPeer(remoteInstanceId, host)) {
                        Log.d(TAG, "Skipped self record ${info.serviceName}")
                        resolving = false
                        pump()
                        return
                    }
                    val peerId = remoteInstanceId ?: info.serviceName
                    val peer = LanPeer(
                        id = peerId,
                        name = advertised
                            ?: info.serviceName.removePrefix("Kineto-").ifBlank { "Kineto phone" },
                        host = host,
                        port = port
                    )
                    if (peer.host.isNotBlank()) {
                        nsdServiceToPeerId[info.serviceName] = peer.id
                        val previous = nsdPeers.put(peer.id, NsdPeer(peer))
                        if (previous == null || previous.peer != peer) {
                            onPeerRef?.invoke(peer)
                        }
                    }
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

    // ------------------------------------------------------------- UDP beacons

    private class UdpPeer(val peer: LanPeer, val seenAt: Long)

    private val udpLock = Any()
    @Volatile
    private var udpSocket: DatagramSocket? = null
    @Volatile
    private var udpRunning = false
    private val udpPeers = ConcurrentHashMap<String, UdpPeer>()
    private val repliedAt = ConcurrentHashMap<String, Long>()

    private fun startUdp(context: Context) {
        synchronized(udpLock) {
            if (udpRunning) return
            try {
                val socket = DatagramSocket(null)
                socket.reuseAddress = true
                socket.broadcast = true
                socket.bind(InetSocketAddress("0.0.0.0", DISCOVERY_PORT))
                udpSocket = socket
                udpRunning = true
                startReceiver(socket)
                startBeaconLoop(socket)
                Log.d(TAG, "UDP discovery on 0.0.0.0:$DISCOVERY_PORT")
            } catch (e: Exception) {
                Log.w(TAG, "Could not open UDP discovery socket", e)
                runCatching { udpSocket?.close() }
                udpSocket = null
                udpRunning = false
            }
        }
    }

    private fun stopUdp() {
        synchronized(udpLock) {
            udpRunning = false
            val socket = udpSocket
            udpSocket = null
            runCatching { socket?.close() }
            udpPeers.clear()
            repliedAt.clear()
        }
    }

    private fun startReceiver(socket: DatagramSocket) {
        Thread({
            val buffer = ByteArray(2048)
            while (udpRunning && udpSocket === socket) {
                try {
                    val packet = DatagramPacket(buffer, buffer.size)
                    socket.receive(packet)
                    handleBeacon(packet)
                } catch (e: Exception) {
                    if (!udpRunning || udpSocket !== socket) break
                    Log.d(TAG, "UDP receive failed: ${e.message}")
                }
            }
        }, "kineto-lan-rx").start()
    }

    private fun startBeaconLoop(socket: DatagramSocket) {
        Thread({
            while (udpRunning && udpSocket === socket) {
                try {
                    sendBeaconToAll(socket)
                    prunePeers()
                } catch (e: Exception) {
                    Log.d(TAG, "UDP beacon failed: ${e.message}")
                }
                try {
                    Thread.sleep(BEACON_INTERVAL_MS)
                } catch (e: InterruptedException) {
                    break
                }
            }
        }, "kineto-lan-beacon").start()
    }

    private fun handleBeacon(packet: DatagramPacket) {
        val raw = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return
        if (json.optString("app") != BEACON_APP) return
        val id = json.optString("id").trim()
        val port = json.optInt("port", 0)
        val host = packet.address?.hostAddress?.trim().orEmpty()
        if (id.isEmpty() || host.isEmpty()) return
        if (isSelfPeer(id, host)) return
        val now = System.currentTimeMillis()
        // Port 0 is a discovery probe from a phone that is not receiving; answer it
        // so the probing phone can find us, but do not list it as a receiver.
        if (port in 1..65535) {
            val name = json.optString("name").trim().ifBlank { "Kineto phone" }
            val peer = LanPeer(id = id, name = name, host = host, port = port)
            val old = udpPeers.put(id, UdpPeer(peer, now))
            if (old == null || old.peer != peer) {
                onPeerRef?.invoke(peer)
            }
        }
        // Reply by unicast only while our own receiver port is live.
        if (!json.optBoolean("reply", false) && LanInbox.serverListening) {
            val last = repliedAt[host] ?: 0L
            if (now - last >= REPLY_MIN_INTERVAL_MS) {
                repliedAt[host] = now
                sendBeaconTo(packet.address, reply = true)
            }
        }
    }

    private fun prunePeers() {
        val now = System.currentTimeMillis()
        val lost = ArrayList<LanPeer>()
        for ((key, value) in udpPeers) {
            if (now - value.seenAt > PEER_TIMEOUT_MS) {
                if (udpPeers.remove(key, value) && !nsdPeers.containsKey(key)) {
                    lost.add(value.peer)
                }
            }
        }
        lost.forEach { onLostRef?.invoke(it.id) }
    }

    private fun beaconPayload(reply: Boolean): ByteArray = JSONObject()
        .put("app", BEACON_APP)
        .put("v", 1)
        .put("id", instanceId)
        .put("name", beaconName.ifBlank { "Android phone" })
        .put("port", if (LanInbox.serverListening) LanInbox.activePort else 0)
        .put("reply", reply)
        .toString()
        .toByteArray(Charsets.UTF_8)

    private fun sendBeaconToAll(socket: DatagramSocket) {
        val data = beaconPayload(reply = false)
        for (target in beaconTargets()) {
            try {
                socket.send(DatagramPacket(data, data.size, target, DISCOVERY_PORT))
            } catch (e: Exception) {
                Log.d(TAG, "Beacon to ${target.hostAddress} failed: ${e.message}")
            }
        }
    }

    private fun sendBeaconTo(address: InetAddress, reply: Boolean) {
        val socket = udpSocket ?: return
        val data = beaconPayload(reply)
        try {
            socket.send(DatagramPacket(data, data.size, address, DISCOVERY_PORT))
        } catch (e: Exception) {
            Log.d(TAG, "Reply beacon to ${address.hostAddress} failed: ${e.message}")
        }
    }

    /**
     * Every address a beacon must go to: the subnet broadcast and the .1 gateway of
     * each active private Wi-Fi/hotspot interface, plus 255.255.255.255.
     */
    private fun beaconTargets(): Set<InetAddress> {
        val targets = LinkedHashSet<InetAddress>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return targets
            for (iface in interfaces) {
                if (!iface.isUp || iface.isLoopback) continue
                val name = iface.name.lowercase()
                if (name.startsWith("rmnet") || name.startsWith("ccmni") ||
                    name.startsWith("pdp") || name.startsWith("tun") ||
                    name.startsWith("tap") || name.startsWith("wg") ||
                    name.startsWith("p2p")
                ) continue
                for (info in iface.interfaceAddresses) {
                    val address = info.address as? Inet4Address ?: continue
                    if (address.isLoopbackAddress || address.isLinkLocalAddress) continue
                    if (!isPrivateIpv4(address)) continue
                    (info.broadcast as? Inet4Address)?.let { targets.add(it) }
                    gatewayIp(info)?.let { targets.add(it) }
                }
            }
        } catch (e: Exception) {
            Log.d(TAG, "Could not list beacon targets", e)
        }
        runCatching { targets.add(InetAddress.getByName("255.255.255.255")) }
        return targets
    }

    private fun isPrivateIpv4(address: InetAddress): Boolean {
        val bytes = address.address
        if (bytes.size != 4) return false
        val first = bytes[0].toInt() and 0xFF
        val second = bytes[1].toInt() and 0xFF
        return first == 10 ||
            (first == 192 && second == 168) ||
            (first == 172 && second in 16..31)
    }

    /** The .1 gateway of a subnet, such as 192.168.0.1 or 192.168.43.1. */
    private fun gatewayIp(info: InterfaceAddress): InetAddress? {
        val address = info.address as? Inet4Address ?: return null
        val prefix = info.networkPrefixLength.toInt()
        if (prefix !in 1..30) return null
        val bytes = address.address
        val value = ((bytes[0].toInt() and 0xFF) shl 24) or
            ((bytes[1].toInt() and 0xFF) shl 16) or
            ((bytes[2].toInt() and 0xFF) shl 8) or
            (bytes[3].toInt() and 0xFF)
        val mask = -1 shl (32 - prefix)
        val gateway = (value and mask) + 1
        if (gateway == value) return null
        val gw = byteArrayOf(
            ((gateway shr 24) and 0xFF).toByte(),
            ((gateway shr 16) and 0xFF).toByte(),
            ((gateway shr 8) and 0xFF).toByte(),
            (gateway and 0xFF).toByte()
        )
        return runCatching { InetAddress.getByAddress(gw) }.getOrNull()
    }
}
