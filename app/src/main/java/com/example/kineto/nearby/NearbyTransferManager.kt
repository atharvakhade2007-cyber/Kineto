package com.example.kineto.nearby

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.OpenableColumns
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.kineto.discovery.VisibilityTileService
import com.example.kineto.model.QueuedItem
import com.example.kineto.network.LanDiscovery
import com.example.kineto.network.LanInbox
import com.example.kineto.repository.HistoryStore
import com.example.kineto.network.LanPeer
import com.example.kineto.network.LanSender
import com.example.kineto.network.NetworkMonitor
import com.example.kineto.prefs.AppPreferences
import com.example.kineto.repository.TransferQueueRepository
import com.example.kineto.service.KinetoServerService
import com.example.kineto.transfer.OverlayHudService
import com.example.kineto.transfer.TransferFlowDirection
import com.example.kineto.transfer.TransferSession
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsClient
import com.google.android.gms.nearby.connection.ConnectionsStatusCodes
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import org.json.JSONObject
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Direct phone-to-phone transfers over Google's Nearby Connections API.
 *
 * This is deliberately independent from the Ktor server used for PC transfers: discovery
 * and transport are handled by Play services (Bluetooth/BLE + Wi-Fi), so there is no
 * address, port or browser involved.
 */
object NearbyTransferManager {

    private const val TAG = "NearbyTransfer"
    private const val SERVICE_ID = "com.example.kineto"

    /** Legacy prefix that marked a small text payload as "the next file is called X". */
    private const val NAME_PREFIX = "F:"

    /** How long a phone accepts one specific tap connection without a confirmation. */
    private const val TAP_TRUST_WINDOW_MS = 20_000L

    /** How long "Visible" stays on before it switches itself off (when enabled). */
    private const val VISIBILITY_AUTO_OFF_MS = 5 * 60_000L

    // A handshake also covers opening provider files (some are copied to cache first),
    // so it is intentionally longer than a plain connection timeout.
    private const val HANDSHAKE_TIMEOUT_MS = 120_000L
    private const val FLOW_TIMEOUT_MS = 45_000L

    data class Device(val endpointId: String, val name: String)

    data class IncomingRequest(
        val endpointId: String,
        val deviceName: String,
        val authCode: String
    )

    enum class Direction { SEND, RECEIVE }

    enum class State { ACTIVE, DONE, FAILED }

    data class Transfer(
        val payloadId: Long,
        val fileName: String,
        val direction: Direction,
        val flowDirection: TransferFlowDirection = TransferFlowDirection.Default,
        val totalBytes: Long = 0L,
        val bytesTransferred: Long = 0L,
        val speedBps: Long = 0L,
        val etaSeconds: Long = 0L,
        val state: State = State.ACTIVE,
        val note: String? = null,
        /** Where the file is on this phone: the saved copy or the picked source. */
        val savedUri: Uri? = null,
        /** The file this phone sent, kept so a failed send can be tried again. */
        val sourceUri: Uri? = null,
        /** The other phone, kept for a retry and for the history list. */
        val peerName: String? = null,
        val peerHost: String? = null,
        val peerPort: Int = 0,
        /** Started while Incognito was on: kept for the active row only, never in history. */
        val incognito: Boolean = false
    ) {
        val progress: Float
            get() = if (totalBytes > 0L) {
                (bytesTransferred.toFloat() / totalBytes).coerceIn(0f, 1f)
            } else {
                0f
            }
    }

    private val _devices = MutableStateFlow<List<Device>>(emptyList())
    val devices: StateFlow<List<Device>> = _devices.asStateFlow()

    private val _transfers = MutableStateFlow<List<Transfer>>(emptyList())
    val transfers: StateFlow<List<Transfer>> = _transfers.asStateFlow()

    /** Last (time, bytes) sample per active transfer, used to smooth speed and ETA. */
    private val transferSamples = ConcurrentHashMap<Long, Pair<Long, Long>>()

    private const val HISTORY_FILE = "transfer_history.json"
    private const val HISTORY_LIMIT = 20

    /** Loads the finished transfers saved by the last run, so "Recent" survives a restart. */
    fun init(context: Context) {
        appContext = context.applicationContext
        if (_transfers.value.isNotEmpty()) return
        val restored = readHistory(context)
        if (restored.isNotEmpty()) _transfers.value = restored
    }

    private fun persistHistory() {
        val context = appContext ?: return
        val finished = _transfers.value
            .filter { it.state != State.ACTIVE && !it.incognito }
            .takeLast(HISTORY_LIMIT)
        runCatching {
            val array = org.json.JSONArray()
            finished.forEach { t ->
                array.put(
                    JSONObject()
                        .put("id", t.payloadId)
                        .put("name", t.fileName)
                        .put("send", t.direction == Direction.SEND)
                        .put("bytes", t.bytesTransferred)
                        .put("total", t.totalBytes)
                        .put("state", t.state.name)
                        .put("note", t.note)
                        .put("saved", t.savedUri?.toString())
                        .put("source", t.sourceUri?.toString())
                        .put("peer", t.peerName)
                        .put("host", t.peerHost)
                        .put("port", t.peerPort)
                )
            }
            val target = File(context.filesDir, HISTORY_FILE)
            val temp = File(context.filesDir, "$HISTORY_FILE.tmp")
            temp.writeText(array.toString())
            if (!temp.renameTo(target)) {
                target.writeText(array.toString())
                temp.delete()
            }
        }
    }

    private fun readHistory(context: Context): List<Transfer> = runCatching {
        val file = File(context.filesDir, HISTORY_FILE)
        if (!file.exists()) return emptyList()
        val array = org.json.JSONArray(file.readText())
        (0 until array.length()).mapNotNull { index ->
            val obj = array.optJSONObject(index) ?: return@mapNotNull null
            Transfer(
                payloadId = obj.optLong("id"),
                fileName = obj.optString("name", "file"),
                direction = if (obj.optBoolean("send")) Direction.SEND else Direction.RECEIVE,
                totalBytes = obj.optLong("total"),
                bytesTransferred = obj.optLong("bytes"),
                state = runCatching { State.valueOf(obj.optString("state")) }
                    .getOrDefault(State.DONE),
                note = obj.optString("note").takeIf { it.isNotBlank() },
                savedUri = obj.optString("saved").takeIf { it.isNotBlank() }?.let(Uri::parse),
                sourceUri = obj.optString("source").takeIf { it.isNotBlank() }?.let(Uri::parse),
                peerName = obj.optString("peer").takeIf { it.isNotBlank() },
                peerHost = obj.optString("host").takeIf { it.isNotBlank() },
                peerPort = obj.optInt("port"),
                incognito = obj.optBoolean("incognito", false)
            )
        }
    }.getOrDefault(emptyList())

    private val _incoming = MutableStateFlow<IncomingRequest?>(null)
    val incoming: StateFlow<IncomingRequest?> = _incoming.asStateFlow()

    private val _isDiscovering = MutableStateFlow(false)
    val isDiscovering: StateFlow<Boolean> = _isDiscovering.asStateFlow()

    private val _isAdvertising = MutableStateFlow(false)
    val isAdvertising: StateFlow<Boolean> = _isAdvertising.asStateFlow()

    /** True while this phone receives over Wi-Fi or hotspot (no Bluetooth needed). */
    private val _lanAdvertising = MutableStateFlow(false)
    val lanVisible: StateFlow<Boolean> = _lanAdvertising.asStateFlow()

    /** True while Google Nearby (Bluetooth / BLE) is advertising. */
    private val _nearbyAdvertising = MutableStateFlow(false)

    private fun refreshAdvertising() {
        _isAdvertising.value = _nearbyAdvertising.value || _lanAdvertising.value
    }

    private val _connectedDevice = MutableStateFlow<String?>(null)
    val connectedDevice: StateFlow<String?> = _connectedDevice.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    /** Single source of truth for the sharing animation overlay. */
    private val _session = MutableStateFlow<TransferSession?>(null)
    val session: StateFlow<TransferSession?> = _session.asStateFlow()

    /** Last time a payload's progress was published, so the UI updates ~10 times a second. */
    private val lastProgressAt = ConcurrentHashMap<Long, Long>()

    /** Last time the Wi-Fi receive counter was published. */
    @Volatile
    private var lanReceiveReportedAt = 0L

    private var clientRef: ConnectionsClient? = null
    private var appContext: Context? = null

    /** endpointId -> remote device name, for every live connection. */
    private val connections = ConcurrentHashMap<String, String>()

    /** Endpoint we asked to connect to, so only the requesting side starts sending. */
    @Volatile
    private var pendingConnectEndpoint: String? = null

    private val pendingUris = ArrayList<Uri>()

    /** Direction chosen in the send sheet, applied to the next transfer. */
    @Volatile
    private var pendingDirection: TransferFlowDirection = TransferFlowDirection.Default

    /** Name we advertised while an NFC tap opened a short auto-accept window. */
    @Volatile
    private var tapAdvertisedName: String? = null

    @Volatile
    private var tapWindowUntil = 0L

    /** Device name we promised to connect to after an NFC tap. */
    @Volatile
    private var pendingTapTarget: String? = null

    /** True when a tap started Wi-Fi receiving that was off before the tap. */
    @Volatile
    private var lanStartedForTap = false

    /**
     * Turns visibility off after a few idle minutes so the phone does not stay
     * discoverable (and its name exposed) indefinitely. Rescheduled while busy.
     */
    private val visibilityAutoOff: Runnable = Runnable { onVisibilityTimeout() }

    private fun onVisibilityTimeout() {
        val context = appContext
        if (context == null || !_isAdvertising.value) return
        AppPreferences.ensureLoaded(context)
        if (!AppPreferences.autoHideVisible.value) return
        if (hasActiveTransfer()) {
            mainHandler.postDelayed(visibilityAutoOff, VISIBILITY_AUTO_OFF_MS)
            return
        }
        stopVisibility(context)
        _message.value = "Receiving turned off after 5 minutes. Tap Visible when you are ready."
    }

    /** True while a send or receive still needs the foreground service. */
    private fun hasActiveTransfer(): Boolean =
        _transfers.value.any { it.state == State.ACTIVE } ||
            _session.value?.let {
                it.phase == TransferSession.Phase.HANDSHAKING ||
                    it.phase == TransferSession.Phase.FLOWING
            } == true

    /**
     * Single teardown path for visibility, used by the manual switch, the quick-settings
     * tile and the five-minute timer. It clears the timer, stops both advertising paths
     * and removes the leftover foreground notification when no transfer needs it.
     */
    fun stopVisibility(context: Context) {
        val app = context.applicationContext
        mainHandler.removeCallbacks(visibilityAutoOff)
        stopAdvertising()
        stopLanAdvertising()
        stopLanDiscovery()
        if (!hasActiveTransfer()) {
            NearbyTransferService.stop(app)
            NearbyTransferService.cancelNotification(app)
        }
        KinetoServerService.stopIfUnused(app)
        VisibilityTileService.requestRefresh(app)
    }

    private var sessionId = 0L

    /** True while this app's window is on screen, so the HUD only overlays other apps. */
    @Volatile
    private var appVisible = false

    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var sessionTimeout: Runnable? = null
    private var flowTimeout: Runnable? = null

    private val openDescriptors = ConcurrentHashMap<Long, ParcelFileDescriptor>()
    private val tempFiles = ConcurrentHashMap<Long, File>()
    private val sendSources = ConcurrentHashMap<Long, Uri>()
    private val receivedPayloads = ConcurrentHashMap<Long, Payload>()
    private val receivedMeta = ArrayDeque<ReceivedMeta>()

    /**
     * A multi-file send is one HUD session, not one per payload. Keeping the batch
     * together stops the first completed file from dismissing the animation while the
     * rest are still streaming.
     */
    private class SendBatch(
        val expected: Int,
        val totalBytes: Long,
        val label: String,
        val sessionId: Long
    ) {
        var remaining = expected
        var failures = 0
        var baseBytes = 0L
    }

    private class ReceiveBatch(
        val expected: Int,
        val totalBytes: Long,
        val label: String,
        val sessionId: Long,
        val endpointId: String
    ) {
        var remaining = expected
        var failures = 0
        var baseBytes = 0L
    }

    @Volatile
    private var currentSendBatch: SendBatch? = null

    @Volatile
    private var currentReceiveBatch: ReceiveBatch? = null

    private val sendBatchByPayload = ConcurrentHashMap<Long, SendBatch>()
    private val receiveBatchByPayload = ConcurrentHashMap<Long, ReceiveBatch>()

    // ---------------------------------------------------------------- discovery

    fun setVisible(context: Context, visible: Boolean) {
        if (visible) {
            startAdvertising(context)
        } else {
            stopVisibility(context)
        }
    }

    fun startAdvertising(context: Context) {
        val client = client(context) ?: return
        if (_nearbyAdvertising.value) return
        val options = AdvertisingOptions.Builder()
            .setStrategy(Strategy.P2P_POINT_TO_POINT)
            .build()
        client.startAdvertising(deviceName(), SERVICE_ID, lifecycleCallback, options)
            .addOnSuccessListener {
                _nearbyAdvertising.value = true
                refreshAdvertising()
                _message.value = "This phone is visible to nearby Kineto devices."
                VisibilityTileService.requestRefresh(appContext)
                scheduleVisibilityAutoOff()
            }
            .addOnFailureListener { error ->
                // A registration that is still live makes the next start fail with 8001.
                // That phone is already visible, so this is success, not an error.
                if (statusCode(error) == ConnectionsStatusCodes.STATUS_ALREADY_ADVERTISING) {
                    _nearbyAdvertising.value = true
                    refreshAdvertising()
                    _message.value = "This phone is visible to nearby Kineto devices."
                    VisibilityTileService.requestRefresh(appContext)
                    scheduleVisibilityAutoOff()
                    return@addOnFailureListener
                }
                Log.w(TAG, "Could not advertise", error)
                _nearbyAdvertising.value = false
                refreshAdvertising()
                _message.value = "Could not become visible: ${describe(error)}"
            }
    }

    fun stopAdvertising() {
        mainHandler.removeCallbacks(visibilityAutoOff)
        clientRef?.let { runCatching { it.stopAdvertising() } }
        _nearbyAdvertising.value = false
        refreshAdvertising()
        VisibilityTileService.requestRefresh(appContext)
    }

    private fun scheduleVisibilityAutoOff() {
        mainHandler.removeCallbacks(visibilityAutoOff)
        val context = appContext ?: return
        AppPreferences.ensureLoaded(context)
        if (!AppPreferences.autoHideVisible.value) return
        mainHandler.postDelayed(visibilityAutoOff, VISIBILITY_AUTO_OFF_MS)
    }

    /** Re-advertises under the new name after the user renames this phone. */
    fun onLocalNameChanged(context: Context) {
        if (_nearbyAdvertising.value) restartAdvertising(context)
        if (_lanAdvertising.value) startLanAdvertising(context)
    }

    fun startDiscovery(context: Context) {
        val client = client(context) ?: return
        if (_isDiscovering.value) return
        _devices.value = emptyList()
        val options = DiscoveryOptions.Builder()
            .setStrategy(Strategy.P2P_POINT_TO_POINT)
            .build()
        client.startDiscovery(SERVICE_ID, discoveryCallback, options)
            .addOnSuccessListener {
                _isDiscovering.value = true
                _message.value = "Looking for nearby phones…"
            }
            .addOnFailureListener { error ->
                if (statusCode(error) == ConnectionsStatusCodes.STATUS_ALREADY_DISCOVERING) {
                    _isDiscovering.value = true
                    return@addOnFailureListener
                }
                Log.w(TAG, "Could not discover", error)
                _isDiscovering.value = false
                if (pendingTapTarget != null || _session.value?.phase == TransferSession.Phase.HANDSHAKING) {
                    failSession("Could not search for phones: ${describe(error)}")
                } else {
                    _message.value = "Could not search for phones: ${describe(error)}"
                }
            }
    }

    fun stopDiscovery() {
        val client = clientRef ?: return
        runCatching { client.stopDiscovery() }
        _isDiscovering.value = false
    }

    // --------------------------------------------------------------- Wi-Fi (LAN)

    private val _lanPeers = MutableStateFlow<List<LanPeer>>(emptyList())
    val lanPeers: StateFlow<List<LanPeer>> = _lanPeers.asStateFlow()

    @Volatile
    private var lanReceiveSession = 0L

    /** Makes this phone visible on Wi-Fi with mDNS, so no Bluetooth is needed. */
    fun startLanAdvertising(context: Context) {
        appContext = context.applicationContext
        _lanAdvertising.value = true
        refreshAdvertising()
        LanDiscovery.advertise(context, localBaseName(), LanDiscovery.LAN_PORT)
        VisibilityTileService.requestRefresh(appContext)
        scheduleVisibilityAutoOff()
    }

    fun stopLanAdvertising() {
        _lanAdvertising.value = false
        refreshAdvertising()
        LanDiscovery.stopAdvertising()
        VisibilityTileService.requestRefresh(appContext)
    }

    /**
     * Wi-Fi-first visibility: receive over the local network with mDNS and the embedded
     * server. No Bluetooth check and no Nearby BLE advertising.
     */
    fun startLanVisibility(context: Context) {
        appContext = context.applicationContext
        // The receiver server binds 0.0.0.0 before beacons advertise its port.
        LanInbox.ensureServer(context)
        startLanAdvertising(context)
        startLanDiscovery(context)
        _message.value = "Visible on Wi-Fi."
        scheduleVisibilityAutoOff()
    }

    fun startLanDiscovery(context: Context) {
        LanDiscovery.discover(
            context,
            onPeer = { peer ->
                if (!LanDiscovery.isSelfPeer(peer.id, peer.host)) {
                    _lanPeers.value = _lanPeers.value.filterNot { it.id == peer.id } + peer
                }
            },
            onLost = { id ->
                _lanPeers.value = _lanPeers.value.filterNot { it.id == id }
            }
        )
    }

    fun stopLanDiscovery() {
        appContext?.let { LanDiscovery.stopDiscovery(it) }
        _lanPeers.value = emptyList()
    }

    /** Display name of a picked file, for the transfer capsule. */
    private fun displayNameOf(context: Context, uri: Uri): String =
        runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/').orEmpty().ifBlank { "file" }

    /** Last phone each queue item was sent to, for the inline Retry action. */
    private val lastPeerByItem = ConcurrentHashMap<String, LanPeer>()

    /** Sends files over Wi-Fi to a phone found with mDNS. */
    fun sendOverLan(
        context: Context,
        peer: LanPeer,
        uris: List<Uri>,
        direction: TransferFlowDirection
    ) {
        if (uris.isEmpty()) {
            _message.value = "Choose files first."
            return
        }
        // Mark the matching queue items as SENDING and remember the target so a failed
        // file can be retried in one tap from its receipt row.
        for (uri in uris) {
            val item = TransferQueueRepository.queue.value.firstOrNull { it.contentUri == uri }
                ?: continue
            lastPeerByItem[item.id] = peer
            if (QueuedItem.isPending(item.status) || item.status == QueuedItem.STATUS_FAILED) {
                TransferQueueRepository.markStatus(item.id, QueuedItem.STATUS_SENDING)
            }
        }
        // One file: show its real name, so the capsule carries the right type mark.
        val label = if (uris.size == 1) displayNameOf(context, uris.first()) else "${uris.size} files"
        val session = startSession(
            phase = TransferSession.Phase.HANDSHAKING,
            outgoing = true,
            direction = direction,
            fileName = label,
            deviceName = peer.name,
            total = 0L
        )
        var lanLastAt = 0L
        var lanLastBytes = 0L
        var lanLastQueuePush = 0L
        var lanSpeed = 0L
        LanSender.send(
            context = context,
            peer = peer,
            uris = uris,
            onState = { state ->
                when (state) {
                    "waiting" -> _message.value = "Waiting for ${peer.name} to accept…"
                    "accepted" -> _message.value = "Sending to ${peer.name} over Wi-Fi…"
                }
            },
            onProgress = { bytes, total ->
                val current = _session.value
                if (current != null && current.id == session) {
                    _session.value = current.copy(
                        phase = TransferSession.Phase.FLOWING,
                        fileName = label,
                        bytes = bytes,
                        total = if (total > 0L) total else current.total
                    )
                }
                val now = SystemClock.elapsedRealtime()
                if (lanLastAt == 0L) {
                    lanLastAt = now
                    lanLastBytes = bytes
                } else if (now - lanLastAt >= 180L || (total > 0L && bytes >= total)) {
                    val dt = now - lanLastAt
                    val delta = bytes - lanLastBytes
                    if (dt > 0L && delta > 0L) {
                        val instant = delta * 1000L / dt
                        lanSpeed = if (lanSpeed <= 0L) instant else (lanSpeed * 2L + instant) / 3L
                    }
                    lanLastAt = now
                    lanLastBytes = bytes
                }
                val shouldPush = now - lanLastQueuePush >= 180L || bytes <= 0L ||
                    (total > 0L && bytes >= total)
                if (!shouldPush) return@send
                lanLastQueuePush = now
                // Share progress with the matching queue item so the row can show it.
                for (uri in uris) {
                    val item = TransferQueueRepository.queue.value
                        .firstOrNull { it.contentUri == uri } ?: continue
                    val done = item.sizeBytes > 0L && item.bytesTransferred >= item.sizeBytes
                    if (!done) {
                        val perFile = (bytes - uris.takeWhile { it != uri }
                            .sumOf { candidate ->
                                TransferQueueRepository.queue.value
                                    .firstOrNull { it.contentUri == candidate }
                                    ?.sizeBytes ?: 0L
                            }).coerceAtLeast(0L)
                        val clamped = perFile.coerceAtMost(
                            if (item.sizeBytes > 0L) item.sizeBytes else Long.MAX_VALUE
                        )
                        val remaining = if (total > 0L) {
                            (total - bytes).coerceAtLeast(0L)
                        } else {
                            (item.sizeBytes - clamped).coerceAtLeast(0L)
                        }
                        val eta = if (lanSpeed > 0L) remaining * 1000L / lanSpeed else 0L
                        TransferQueueRepository.markProgress(item.id, clamped, lanSpeed, eta)
                    }
                }
            },
            onFileResult = { uri, ok, note ->
                val item = TransferQueueRepository.queue.value
                    .firstOrNull { it.contentUri == uri }
                if (item != null) {
                    if (ok) {
                        TransferQueueRepository.markCompleted(item.id)
                    } else {
                        TransferQueueRepository.markFailed(
                            item.id,
                            note ?: "Could not send ${item.fileName}."
                        )
                    }
                }
            },
            onDone = { ok, note ->
                _message.value = when {
                    note != null -> note
                    ok -> "Sent to ${peer.name} over Wi-Fi."
                    else -> "Could not finish the Wi-Fi transfer."
                }
                if (ok) {
                    appContext?.let { AppPreferences.rememberPeer(it, peer) }
                } else {
                    // Keep any waiting or active item as FAILED so the user can retry it.
                    for (uri in uris) {
                        val item = TransferQueueRepository.queue.value
                            .firstOrNull { it.contentUri == uri }
                        if (item != null && (QueuedItem.isActive(item.status) ||
                                item.status == QueuedItem.STATUS_PAUSED)
                        ) {
                            TransferQueueRepository.markFailed(
                                item.id,
                                note ?: "Could not finish the Wi-Fi transfer."
                            )
                        }
                        // Keep a failed Wi-Fi send in Recent so it can be tried again.
                        upsertTransfer(
                            Transfer(
                                payloadId = System.nanoTime(),
                                fileName = displayNameOf(context, uri),
                                direction = Direction.SEND,
                                flowDirection = direction,
                                state = State.FAILED,
                                sourceUri = uri,
                                peerName = peer.name,
                                peerHost = peer.host,
                                peerPort = peer.port
                            )
                        )
                    }
                }
                finishSession(ok, session)
            }
        )
    }

    /**
     * Retries one failed queue item over its last Wi-Fi peer. When there is no known
     * peer (for example a received file), it only moves back to the waiting list.
     */
    fun retryQueuedItem(context: Context, itemId: String) {
        val item = TransferQueueRepository.queue.value.firstOrNull { it.id == itemId } ?: return
        val peer = lastPeerByItem[itemId]
        if (peer == null) {
            TransferQueueRepository.retry(itemId)
            _message.value = "${item.fileName} is back in the queue. Pick a phone to send it."
            return
        }
        TransferQueueRepository.retry(itemId)
        val direction = AppPreferences.flowDirection.value
        sendOverLan(context, peer, listOf(item.contentUri), direction)
    }

    /** Receiver side: shows the HUD before the first byte lands. */
    fun beginLanReceive(deviceName: String, fileCount: Int, totalBytes: Long) {
        lanReceiveSession = startSession(
            phase = TransferSession.Phase.HANDSHAKING,
            outgoing = false,
            direction = TransferFlowDirection.Default,
            fileName = if (fileCount == 1) "Incoming file…" else "$fileCount incoming files…",
            deviceName = deviceName,
            total = totalBytes
        )
    }

    fun markLanReceiveFlowing(fileName: String, totalBytes: Long) {
        val current = _session.value ?: return
        if (current.id != lanReceiveSession) return
        _session.value = current.copy(
            phase = TransferSession.Phase.FLOWING,
            fileName = fileName,
            total = if (totalBytes > 0L) totalBytes else current.total
        )
    }

    fun reportLanReceive(bytes: Long) {
        val current = _session.value ?: return
        if (current.id != lanReceiveSession) return
        val now = SystemClock.elapsedRealtime()
        // Copying the session thousands of times a second only costs frames. Ten updates
        // a second look the same to the eye.
        if (now - lanReceiveReportedAt < 100L && (current.total <= 0L || bytes < current.total)) {
            return
        }
        lanReceiveReportedAt = now
        _session.value = current.copy(bytes = bytes)
    }

    fun finishLanReceive(success: Boolean, note: String?) {
        if (note != null) _message.value = note
        finishSession(success, lanReceiveSession)
    }

    // --------------------------------------------------------------- connecting

    fun connectAndSend(
        context: Context,
        device: Device,
        uris: List<Uri>,
        direction: TransferFlowDirection = TransferFlowDirection.Default
    ) {
        if (uris.isEmpty()) {
            _message.value = "Choose files first."
            return
        }
        val client = client(context) ?: return
        pendingDirection = direction
        synchronized(pendingUris) {
            pendingUris.clear()
            pendingUris.addAll(uris)
        }
        startSession(
            phase = TransferSession.Phase.HANDSHAKING,
            outgoing = true,
            direction = direction,
            fileName = "Preparing files…",
            deviceName = device.name,
            total = 0L
        )

        // A connection may already be up (this phone accepted the peer's request, or a
        // transfer just finished). Reuse it instead of asking Nearby again - a second
        // request to a connected endpoint fails with 8003 and drops the files.
        val existing = existingEndpointFor(device)
        if (existing != null) {
            pendingConnectEndpoint = null
            _connectedDevice.value = device.name
            sendPendingTo(existing)
            return
        }

        pendingConnectEndpoint = device.endpointId
        stopDiscovery()
        client.requestConnection(deviceName(), device.endpointId, lifecycleCallback)
            .addOnFailureListener { error ->
                Log.w(TAG, "Could not request connection", error)
                val reuse = existingEndpointFor(device)
                if (reuse != null && statusCode(error) == ConnectionsStatusCodes.STATUS_ALREADY_CONNECTED_TO_ENDPOINT) {
                    pendingConnectEndpoint = null
                    _connectedDevice.value = device.name
                    _message.value = "Already connected to ${device.name} - sending now."
                    sendPendingTo(reuse)
                } else {
                    pendingConnectEndpoint = null
                    failSession("Could not reach ${device.name}: ${describe(error)}")
                }
            }
    }

    fun accept(context: Context, request: IncomingRequest) {
        val client = client(context) ?: return
        _incoming.value = null
        trustPeer(request.deviceName)
        startSession(
            phase = TransferSession.Phase.HANDSHAKING,
            outgoing = false,
            direction = TransferFlowDirection.Default,
            fileName = "Incoming files…",
            deviceName = request.deviceName,
            total = 0L
        )
        client.acceptConnection(request.endpointId, payloadCallback)
            .addOnFailureListener { error ->
                Log.w(TAG, "Could not accept connection", error)
                failSession("Could not accept ${request.deviceName}: ${describe(error)}")
            }
        connections[request.endpointId] = request.deviceName
        _connectedDevice.value = request.deviceName
    }

    fun reject(context: Context, request: IncomingRequest) {
        val client = client(context) ?: return
        _incoming.value = null
        runCatching { client.rejectConnection(request.endpointId) }
    }

    fun disconnect() {
        clientRef?.let { client ->
            runCatching { client.stopAllEndpoints() }
            runCatching { client.stopDiscovery() }
        }
        connections.clear()
        pendingConnectEndpoint = null
        _connectedDevice.value = null
        stopAdvertising()
        stopLanAdvertising()
        stopLanDiscovery()
        appContext?.let { KinetoServerService.stopIfUnused(it) }
        _isDiscovering.value = false
        if (_session.value?.phase == TransferSession.Phase.HANDSHAKING) {
            failSession("The connection was closed.")
        }
    }

    /** Forgets the connection to a phone, so the next send reconnects fresh. */
    fun disconnectFrom(device: Device) {
        val client = clientRef ?: return
        val endpointId = existingEndpointFor(device) ?: return
        runCatching { client.disconnectFromEndpoint(endpointId) }
        connections.remove(endpointId)
        if (connections.isEmpty()) _connectedDevice.value = null
    }

    // ------------------------------------------------------------------ sending

    private fun sendPendingTo(endpointId: String?) {
        val uris: List<Uri> = synchronized(pendingUris) {
            val copy = pendingUris.toList()
            pendingUris.clear()
            copy
        }
        if (uris.isEmpty()) return
        if (endpointId == null) {
            _message.value = "No phone is connected yet. Tap a phone in the list to send."
            failSession("No phone is connected.")
            return
        }
        val client = clientRef ?: return
        val context = appContext ?: return
        val direction = pendingDirection
        _message.value = "Preparing ${uris.size} file(s)…"

        executor.execute {
            // Open every file before sending anything. The receiver sizes its progress
            // batch from the count in the first metadata payload, so files that cannot
            // be read must be dropped before that count is decided.
            val prepared = ArrayList<PreparedSend>(uris.size)
            var unreadable = 0
            for (uri in uris) {
                val (name, size) = readMetadata(context, uri)
                val outgoing = openPayload(context, uri)
                if (outgoing == null) {
                    Log.w(TAG, "Could not open $uri")
                    _message.value = "Could not read $name on this phone."
                    unreadable++
                    continue
                }
                val payloadId = outgoing.payload.id
                if (outgoing.descriptor != null) {
                    openDescriptors[payloadId] = outgoing.descriptor
                }
                if (outgoing.tempFile != null) tempFiles[payloadId] = outgoing.tempFile
                sendSources[payloadId] = uri
                prepared += PreparedSend(name, size, outgoing)
            }

            val active = _session.value
            if (active == null || active.isTerminal) {
                prepared.forEach { file ->
                    sendSources.remove(file.outgoing.payload.id)
                    releaseSendPayload(file.outgoing.payload.id)
                }
                return@execute
            }
            if (prepared.isEmpty()) {
                failSession("Could not read the selected files.")
                return@execute
            }

            val knownTotal = if (prepared.all { it.size > 0L }) {
                prepared.sumOf { it.size }
            } else {
                0L
            }
            val label = if (prepared.size == 1) {
                prepared.first().name
            } else {
                "${prepared.size} files"
            }
            val reuseExisting = active.outgoing && currentSendBatch == null
            val batchSessionId = if (reuseExisting) {
                clearSessionTimeout()
                _session.value = active.copy(
                    phase = TransferSession.Phase.FLOWING,
                    fileName = label,
                    total = knownTotal
                )
                armFlowTimeout(active.id)
                active.id
            } else {
                startSession(
                    phase = TransferSession.Phase.FLOWING,
                    outgoing = true,
                    direction = direction,
                    fileName = label,
                    deviceName = connections[endpointId],
                    total = knownTotal
                )
            }
            val batch = SendBatch(
                expected = prepared.size,
                totalBytes = knownTotal,
                label = label,
                sessionId = batchSessionId
            )
            // Files that vanished between the picker and the send are failures too, so
            // the session does not report success when only some files went out.
            batch.failures = unreadable
            currentSendBatch = batch

            prepared.forEachIndexed { index, file ->
                val name = file.name
                val size = file.size
                val payload = file.outgoing.payload
                sendBatchByPayload[payload.id] = batch
                upsertTransfer(
                    Transfer(
                        payloadId = payload.id,
                        fileName = name,
                        direction = Direction.SEND,
                        flowDirection = direction,
                        totalBytes = size,
                        sourceUri = sendSources[payload.id],
                        peerName = connections[endpointId]
                    )
                )
                val current = _session.value
                if (current != null && current.id == batch.sessionId) {
                    _session.value = current.copy(
                        phase = TransferSession.Phase.FLOWING,
                        fileName = batch.label,
                        total = batch.totalBytes
                    )
                }

                runCatching {
                    client.sendPayload(
                        endpointId,
                        Payload.fromBytes(
                            metaPayload(
                                name,
                                size,
                                direction,
                                index + 1,
                                prepared.size,
                                batch.totalBytes
                            )
                        )
                    )
                }.onFailure { error ->
                    Log.w(TAG, "Could not send metadata for $name", error)
                }

                val task = runCatching { client.sendPayload(endpointId, payload) }.getOrNull()
                if (task == null) {
                    Log.w(TAG, "Could not queue $name for sending")
                    releaseSendPayload(payload.id)
                    updateTransfer(payload.id) { it.copy(state = State.FAILED) }
                    _message.value = "Could not send $name."
                    failSendPayload(payload.id)
                } else {
                    task.addOnFailureListener { error ->
                        Log.w(TAG, "Send failed for $name", error)
                        releaseSendPayload(payload.id)
                        updateTransfer(payload.id) { it.copy(state = State.FAILED) }
                        _message.value = "Could not send $name: ${describe(error)}"
                        failSendPayload(payload.id)
                    }
                }
            }
        }
    }

    private fun failSendPayload(payloadId: Long) {
        val batch = sendBatchByPayload.remove(payloadId) ?: return
        batch.remaining--
        batch.failures++
        maybeFinishSendBatch(batch)
    }

    private fun completeSendPayload(payloadId: Long, finalBytes: Long) {
        val batch = sendBatchByPayload.remove(payloadId) ?: return
        batch.baseBytes += finalBytes.coerceAtLeast(0L)
        batch.remaining--
        val current = _session.value
        if (current != null && current.id == batch.sessionId && batch.remaining > 0) {
            _session.value = current.copy(
                phase = TransferSession.Phase.FLOWING,
                bytes = if (batch.totalBytes > 0L) {
                    batch.baseBytes.coerceAtMost(batch.totalBytes)
                } else {
                    batch.baseBytes
                },
                total = batch.totalBytes
            )
            armFlowTimeout(batch.sessionId)
        }
        maybeFinishSendBatch(batch)
    }

    private fun maybeFinishSendBatch(batch: SendBatch) {
        if (batch.remaining > 0) return
        if (currentSendBatch === batch) currentSendBatch = null
        finishSession(batch.failures == 0, batch.sessionId)
    }

    private class OutgoingPayload(
        val payload: Payload,
        val descriptor: ParcelFileDescriptor?,
        val tempFile: File?
    )

    /** A payload that was opened successfully and is ready to send. */
    private class PreparedSend(
        val name: String,
        val size: Long,
        val outgoing: OutgoingPayload
    )

    /**
     * Nearby streams FILE payloads itself, which needs seekable storage. Document
     * providers can hand out pipes, so those are copied to the cache first.
     */
    private fun openPayload(context: Context, uri: Uri): OutgoingPayload? {
        val descriptor = try {
            context.contentResolver.openFileDescriptor(uri, "r")
        } catch (e: Exception) {
            Log.w(TAG, "Could not open $uri", e)
            null
        }
        if (descriptor != null) {
            val size = runCatching { descriptor.statSize }.getOrDefault(-1L)
            if (size >= 0L) {
                val payload = try {
                    Payload.fromFile(descriptor)
                } catch (e: Exception) {
                    Log.w(TAG, "Could not build payload for $uri", e)
                    runCatching { descriptor.close() }
                    return null
                }
                return OutgoingPayload(payload, descriptor, null)
            }
            runCatching { descriptor.close() }
        }

        val temp = try {
            val file = File.createTempFile("share-", ".tmp", context.cacheDir)
            context.contentResolver.openInputStream(uri)?.use { input ->
                file.outputStream().use { output -> input.copyTo(output, 256 * 1024) }
            } ?: return null
            file
        } catch (e: Exception) {
            Log.w(TAG, "Could not copy $uri to cache", e)
            return null
        }
        if (temp.length() <= 0L) {
            temp.delete()
            return null
        }
        val payload = try {
            Payload.fromFile(temp)
        } catch (e: Exception) {
            Log.w(TAG, "Could not build payload for $temp", e)
            temp.delete()
            return null
        }
        return OutgoingPayload(payload, null, temp)
    }

    private fun clearPending() {
        synchronized(pendingUris) { pendingUris.clear() }
    }

    // ---------------------------------------------------------------- receiving

    private fun finishReceive(payloadId: Long) {
        val payload = receivedPayloads.remove(payloadId)
        val transfer = _transfers.value.firstOrNull { it.payloadId == payloadId }
        val name = transfer?.fileName ?: "received-file"
        val totalBytes = transfer?.totalBytes ?: 0L
        if (payload == null) {
            _message.value = "Could not read $name."
            updateTransfer(payloadId) { it.copy(state = State.FAILED) }
            completeReceivePayload(payloadId, false)
            return
        }
        val context = appContext
        if (context == null) {
            _message.value = "Could not read $name."
            updateTransfer(payloadId) { it.copy(state = State.FAILED) }
            completeReceivePayload(payloadId, false)
            return
        }

        executor.execute {
            var success = false
            var savedUri: Uri? = null
            var note: String? = null
            AppPreferences.ensureLoaded(context)
            val skipIdentical = AppPreferences.skipIdenticalFiles.value
            try {
                // Received payloads expose a ParcelFileDescriptor even on Android 7-9,
                // where asJavaFile() is always null. Use the descriptor-backed stream on
                // every API level so minSdk 24 actually receives files.
                val descriptor = payload.asFile()?.asParcelFileDescriptor()
                val input = descriptor?.let { ParcelFileDescriptor.AutoCloseInputStream(it) }
                if (input == null) {
                    _message.value = "Could not read $name."
                } else {
                    val result = NearbyFileStore.save(
                        context = context,
                        rawName = name,
                        input = input,
                        skipIdentical = skipIdentical,
                        expectedSize = totalBytes,
                        treeUri = AppPreferences.saveTree(context)
                    )
                    when {
                        result.uri != null -> {
                            savedUri = result.uri
                            upsertQueueItem(name, totalBytes, result.uri)
                            _message.value = "Received $name"
                            success = true
                        }

                        result.skippedAsDuplicate -> {
                            // The bytes are already on this phone. Report success so the
                            // batch does not look failed, but make it visible that nothing
                            // new was written.
                            note = "Skipped"
                            _message.value =
                                "Already had $name — identical copy skipped."
                            success = true
                        }

                        else -> _message.value = "Could not save $name."
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Could not store $name", e)
                _message.value = "Could not save $name."
            }

            updateTransfer(payloadId) {
                it.copy(
                    state = if (success) State.DONE else State.FAILED,
                    bytesTransferred = if (success) it.totalBytes.coerceAtLeast(it.bytesTransferred) else it.bytesTransferred,
                    savedUri = savedUri,
                    note = note
                )
            }
            completeReceivePayload(payloadId, success)
        }
    }

    /** Counts a finished file immediately so the next file's progress does not drop. */
    private fun addReceiveBatchBytes(payloadId: Long, finalBytes: Long) {
        if (!receivedPayloads.containsKey(payloadId)) return
        val batch = receiveBatchByPayload[payloadId] ?: return
        batch.baseBytes += finalBytes.coerceAtLeast(0L)
    }

    private fun completeReceivePayload(payloadId: Long, success: Boolean) {
        val batch = receiveBatchByPayload.remove(payloadId) ?: return
        batch.remaining--
        if (!success) batch.failures++
        val current = _session.value
        if (current != null && current.id == batch.sessionId && batch.remaining > 0) {
            _session.value = current.copy(
                phase = TransferSession.Phase.FLOWING,
                bytes = if (batch.totalBytes > 0L) {
                    batch.baseBytes.coerceAtMost(batch.totalBytes)
                } else {
                    batch.baseBytes
                },
                total = batch.totalBytes
            )
            armFlowTimeout(batch.sessionId)
        }
        if (batch.remaining <= 0) {
            if (currentReceiveBatch === batch) currentReceiveBatch = null
            finishSession(batch.failures == 0, batch.sessionId)
        }
    }

    private fun trackReceiveBatch(payload: Payload, endpointId: String, meta: ReceivedMeta) {
        val running = currentReceiveBatch
        if (running != null && running.remaining > 0 && running.endpointId == endpointId) {
            receiveBatchByPayload[payload.id] = running
            armFlowTimeout(running.sessionId)
            return
        }

        val count = meta.count.coerceAtLeast(1)
        val batchTotal = if (meta.batchTotal > 0L) meta.batchTotal else meta.size
        val label = if (count > 1) "$count files" else meta.name
        val existing = _session.value
        val sessionId = if (existing != null && !existing.isTerminal && !existing.outgoing) {
            clearSessionTimeout()
            _session.value = existing.copy(
                phase = TransferSession.Phase.FLOWING,
                direction = meta.direction,
                fileName = label,
                deviceName = connections[endpointId] ?: existing.deviceName,
                total = batchTotal
            )
            armFlowTimeout(existing.id)
            existing.id
        } else {
            startSession(
                phase = TransferSession.Phase.FLOWING,
                outgoing = false,
                direction = meta.direction,
                fileName = label,
                deviceName = connections[endpointId],
                total = batchTotal
            )
        }

        val batch = ReceiveBatch(
            expected = count,
            totalBytes = batchTotal,
            label = label,
            sessionId = sessionId,
            endpointId = endpointId
        )
        currentReceiveBatch = batch
        receiveBatchByPayload[payload.id] = batch
    }

    private fun upsertQueueItem(name: String, size: Long, uri: Uri) {
        TransferQueueRepository.enqueue(
            QueuedItem(
                fileName = name,
                mimeType = NearbyFileStore.mimeFor(name),
                sizeBytes = size,
                contentUri = uri,
                status = QueuedItem.STATUS_RECEIVED,
                bytesTransferred = size
            )
        )
    }

    // ---------------------------------------------------------------- callbacks

    private val discoveryCallback = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            val name = info.endpointName.ifBlank { "Nearby phone" }
            val device = Device(endpointId, name)
            if (_devices.value.none { it.endpointId == endpointId }) {
                _devices.value = _devices.value + device
            }

            // An NFC tap told us exactly which phone to talk to, so connect without a tap.
            val target = pendingTapTarget
            if (target != null && matchesTapTarget(name, target)) {
                pendingTapTarget = null
                val context = appContext
                if (context != null) {
                    val uris = synchronized(pendingUris) { pendingUris.toList() }
                    connectAndSend(context, device, uris, pendingDirection)
                }
            }
        }

        override fun onEndpointLost(endpointId: String) {
            _devices.value = _devices.value.filterNot { it.endpointId == endpointId }
        }
    }

    private val lifecycleCallback = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            Log.d(
                TAG,
                "Connection initiated with ${info.endpointName} incoming=${info.isIncomingConnection}"
            )

            val client = clientRef
            val name = info.endpointName.ifBlank { "Nearby phone" }

            // Both sides must accept before the connection exists. The phone that started
            // the transfer already confirmed it by tapping Send, so it accepts here.
            if (!info.isIncomingConnection) {
                if (client == null) return
                client.acceptConnection(endpointId, payloadCallback)
                    .addOnFailureListener { error ->
                        Log.w(TAG, "Could not accept outgoing connection", error)
                        pendingConnectEndpoint = null
                        failSession("Could not connect to $name: ${describe(error)}")
                    }
                connections[endpointId] = name
                _connectedDevice.value = name
                _message.value = "Connecting to $name…"
                return
            }
            val context = appContext
            if (context != null) AppPreferences.ensureLoaded(context)
            // "Always accept" only skips the prompt for phones this one already accepted.
            // A brand-new phone always asks first, so a stranger cannot push files in.
            val autoAccept = context != null &&
                (isTapTrustOpen() ||
                    (AppPreferences.nearbyAutoAccept.value && isTrustedPeer(name)))
            if (autoAccept) {
                if (client != null) {
                    client.acceptConnection(endpointId, payloadCallback)
                        .addOnFailureListener { error ->
                            Log.w(TAG, "Could not accept connection", error)
                            failSession("Could not accept $name: ${describe(error)}")
                        }
                    connections[endpointId] = name
                    _connectedDevice.value = name
                    _message.value = "Connected to $name"
                    startSession(
                        phase = TransferSession.Phase.HANDSHAKING,
                        outgoing = false,
                        direction = TransferFlowDirection.Default,
                        fileName = "Incoming files…",
                        deviceName = name,
                        total = 0L
                    )
                }
                return
            }

            _incoming.value = IncomingRequest(
                endpointId = endpointId,
                deviceName = name,
                authCode = info.authenticationDigits
            )
        }

        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            Log.d(
                TAG,
                "Connection result for $endpointId: success=${result.status.isSuccess} " +
                    "code=${result.status.statusCode}"
            )
            val wasOurRequest = pendingConnectEndpoint == endpointId
            if (result.status.isSuccess) {
                val name = _devices.value.firstOrNull { it.endpointId == endpointId }?.name
                    ?: connections[endpointId]
                    ?: "Nearby phone"
                connections[endpointId] = name
                _connectedDevice.value = name
                trustPeer(name)
                stopDiscovery()
                pendingConnectEndpoint = null
                // Only the phone that requested the connection sends. The receiver also
                // gets a result callback for its acceptConnection() call, and must not
                // drain any pending outgoing selection into this fresh connection.
                if (wasOurRequest) {
                    sendPendingTo(endpointId)
                }
            } else {
                Log.w(TAG, "Connection rejected with code ${result.status.statusCode}")
                pendingConnectEndpoint = null
                if (wasOurRequest || _session.value?.phase == TransferSession.Phase.HANDSHAKING) {
                    failSession("Connection was not accepted (code ${result.status.statusCode}).")
                } else {
                    _message.value =
                        "Connection was not accepted (code ${result.status.statusCode})."
                }
            }
        }

        override fun onDisconnected(endpointId: String) {
            connections.remove(endpointId)
            if (connections.isEmpty()) _connectedDevice.value = null
            val session = _session.value
            val hasActiveTransfer = _transfers.value.any { it.state == State.ACTIVE }
            // A disconnect after the last payload finished is normal: the file may
            // still be moving from the temporary descriptor into Downloads.
            if (session != null && !session.isTerminal &&
                (session.phase == TransferSession.Phase.HANDSHAKING || hasActiveTransfer)
            ) {
                failSession("The connection to the other phone was lost.")
            }
        }
    }

    private val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            when (payload.type) {
                Payload.Type.BYTES -> {
                    val text = payload.asBytes()?.toString(Charsets.UTF_8) ?: return
                    val meta = parseMeta(text) ?: return
                    synchronized(receivedMeta) { receivedMeta.addLast(meta) }
                }

                Payload.Type.FILE -> {
                    val meta = synchronized(receivedMeta) { receivedMeta.pollFirst() }
                        ?: ReceivedMeta(
                            name = "received-file",
                            size = 0L,
                            direction = TransferFlowDirection.Default,
                            count = 1,
                            batchTotal = 0L
                        )
                    receivedPayloads[payload.id] = payload
                    upsertTransfer(
                        Transfer(
                            payloadId = payload.id,
                            fileName = meta.name,
                            direction = Direction.RECEIVE,
                            flowDirection = meta.direction,
                            totalBytes = meta.size
                        )
                    )
                    trackReceiveBatch(payload, endpointId, meta)
                }

                else -> Unit
            }
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
            val id = update.payloadId
            val transfer = _transfers.value.firstOrNull { it.payloadId == id } ?: return
            when (update.status) {
                PayloadTransferUpdate.Status.IN_PROGRESS -> {
                    val now = SystemClock.elapsedRealtime()
                    val last = lastProgressAt.put(id, now) ?: 0L
                    val finished = update.totalBytes > 0L &&
                        update.bytesTransferred >= update.totalBytes
                    if (now - last >= 100L || finished) {
                        updateTransfer(id) {
                            it.copy(
                                bytesTransferred = update.bytesTransferred,
                                totalBytes = if (update.totalBytes > 0) update.totalBytes else it.totalBytes
                            )
                        }
                        updateSessionFrom(transfer, update.bytesTransferred, update.totalBytes)
                    }
                }

                PayloadTransferUpdate.Status.SUCCESS -> {
                    lastProgressAt.remove(id)
                    val finalBytes = update.totalBytes.coerceAtLeast(transfer.totalBytes)
                    updateTransfer(id) {
                        it.copy(
                            bytesTransferred = update.totalBytes.coerceAtLeast(it.bytesTransferred),
                            totalBytes = finalBytes,
                            state = State.DONE
                        )
                    }
                    when (transfer.direction) {
                        Direction.SEND -> {
                            releaseSendPayload(id)
                            sendSources.remove(id)?.let { markQueuedSent(it) }
                            _message.value = "Sent ${transfer.fileName}"
                            completeSendPayload(id, finalBytes)
                        }

                        // The receive batch finishes after the file is actually written,
                        // so a save failure is reported instead of a false "completed".
                        // Writing to storage can take a while; do not call that a stall.
                        Direction.RECEIVE -> {
                            if (receivedPayloads.containsKey(id)) {
                                addReceiveBatchBytes(id, finalBytes)
                                clearSessionTimeout()
                                finishReceive(id)
                            }
                        }
                    }
                }

                else -> {
                    lastProgressAt.remove(id)
                    if (transfer.direction == Direction.SEND) {
                        updateTransfer(id) { it.copy(state = State.FAILED) }
                        releaseSendPayload(id)
                        _message.value = "Could not send ${transfer.fileName}."
                        failSendPayload(id)
                    } else if (receivedPayloads.remove(id) != null) {
                        updateTransfer(id) { it.copy(state = State.FAILED) }
                        _message.value = "Could not receive ${transfer.fileName}."
                        completeReceivePayload(id, false)
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ helpers

    fun showMessage(text: String) {
        _message.value = text
    }

    fun clearMessage() {
        _message.value = null
    }

    fun clearTransfers() {
        _transfers.value = _transfers.value.filter { it.state == State.ACTIVE }
        persistHistory()
    }

    /** Stops the transfer in progress: the Wi-Fi stream and the Nearby connection. */
    fun cancelActive() {
        LanSender.cancel()
        clientRef?.let { runCatching { it.stopAllEndpoints() } }
        connections.clear()
        _connectedDevice.value = null
        val current = _session.value
        if (current != null && !current.isTerminal) {
            failSession("Transfer cancelled.")
        } else {
            _message.value = "Transfer cancelled."
        }
    }

    /**
     * Tries a failed send again. A Wi-Fi send goes straight back to the same address; a
     * Nearby send searches for the same phone name and connects again.
     */
    fun retry(context: Context, transfer: Transfer) {
        val uri = transfer.sourceUri ?: run {
            _message.value = "This file is no longer available to send."
            return
        }
        val name = transfer.peerName
        val host = transfer.peerHost
        if (!host.isNullOrBlank()) {
            sendOverLan(
                context,
                LanPeer(
                    id = host,
                    name = name ?: "Kineto phone",
                    host = host,
                    port = if (transfer.peerPort > 0) transfer.peerPort else LanDiscovery.LAN_PORT
                ),
                listOf(uri),
                transfer.flowDirection
            )
            return
        }
        if (name.isNullOrBlank()) {
            _message.value = "Choose the phone again to resend."
            return
        }
        connectFromTap(context, name, transfer.flowDirection, listOf(uri))
    }

    private fun client(context: Context): ConnectionsClient? {
        appContext = context.applicationContext
        clientRef?.let { return it }
        return try {
            Nearby.getConnectionsClient(context.applicationContext).also { clientRef = it }
        } catch (e: Exception) {
            Log.e(TAG, "Google Play services is not available", e)
            _message.value = "Google Play services is required for phone-to-phone transfers."
            null
        }
    }

    private fun existingEndpointFor(device: Device): String? {
        if (connections.containsKey(device.endpointId)) return device.endpointId
        return connections.entries.firstOrNull { it.value == device.name }?.key
    }

    private fun baseDeviceName(): String {
        val model = Build.MODEL?.trim().orEmpty()
        return model.ifBlank { "Android phone" }
    }

    /** The user's chosen name, falling back to the phone model. */
    private fun localBaseName(): String {
        val custom = appContext?.let { context -> AppPreferences.displayName(context) }.orEmpty()
        return custom.ifBlank { baseDeviceName() }
    }

    /** Advertised name, carrying the NFC tap suffix while that short window is open. */
    private fun deviceName(): String = tapAdvertisedName ?: localBaseName()

    // ------------------------------------------------------------- tap handshake

    fun isTapTrustOpen(): Boolean = System.currentTimeMillis() < tapWindowUntil

    /** Remembers a peer so a repeat send reconnects without a prompt, for 30 days. */
    private fun trustPeer(name: String) {
        val context = appContext ?: return
        if (name.isBlank()) return
        AppPreferences.trustPeer(context, name)
    }

    private fun isTrustedPeer(name: String): Boolean {
        val context = appContext ?: return false
        return AppPreferences.isTrustedPeer(context, name)
    }

    /**
     * Called by the NFC card-emulation service when another phone taps this one.
     *
     * Opens a short window where the next incoming connection is accepted without a
     * prompt, and re-advertises under a unique suffix so the tapping phone can pick this
     * endpoint out of the list. Returns the tiny JSON beacon served over NFC - no IP, no
     * port and no file content travels over NFC.
     */
    @Synchronized
    fun prepareTapOffer(context: Context): String {
        val app = context.applicationContext
        appContext = app
        val suffix = (1000 + (Math.random() * 9000).toInt()).toString()
        val name = "${localBaseName()} $suffix"
        tapAdvertisedName = name
        tapWindowUntil = System.currentTimeMillis() + TAP_TRUST_WINDOW_MS
        // This runs inside an NFC callback, where Android 12+ refuses a fresh foreground
        // service; start quietly and rely on the tile/app for a long-lived service.
        NearbyTransferService.startIfPermitted(app)

        // Arm the Wi-Fi receiver right now when a local address exists, even if
        // visibility was off before the tap. Otherwise fall back to Nearby advertising.
        val monitor = NetworkMonitor(app)
        val host = runCatching { monitor.currentStatus() }.getOrNull()?.ipAddress
            ?.takeIf { monitor.hasLanAddress() }
        if (host != null) {
            runCatching {
                ContextCompat.startForegroundService(
                    app,
                    Intent(app, KinetoServerService::class.java)
                        .setAction(KinetoServerService.ACTION_START)
                )
            }
            if (!_lanAdvertising.value) lanStartedForTap = true
            startLanVisibility(app)
        } else {
            restartAdvertising(app)
        }
        _message.value = "Tap received — ready to receive a Kineto transfer."
        VisibilityTileService.requestRefresh(app)
        mainHandler.postDelayed({
            if (tapAdvertisedName == name && System.currentTimeMillis() >= tapWindowUntil) {
                tapAdvertisedName = null
                if (_nearbyAdvertising.value) restartAdvertising(app)
                if (lanStartedForTap) {
                    lanStartedForTap = false
                    stopLanAdvertising()
                    stopLanDiscovery()
                    appContext?.let { KinetoServerService.stopIfUnused(it) }
                }
                VisibilityTileService.requestRefresh(appContext)
            }
        }, TAP_TRUST_WINDOW_MS + 1_000L)
        val payload = JSONObject().put("d", name)
        if (host != null) {
            payload.put("ip", host)
            payload.put("port", LanDiscovery.LAN_PORT)
            payload.put("pin", TransferQueueRepository.sessionPin.value)
        }
        return payload.toString()
    }

    /**
     * Sender side of a tap: remember the phone we just touched and send the files waiting in
     * the send sheet as soon as that endpoint appears.
     */
    fun connectFromTap(
        context: Context,
        advertisedName: String,
        direction: TransferFlowDirection,
        uris: List<Uri> = emptyList()
    ) {
        if (uris.isNotEmpty()) {
            synchronized(pendingUris) {
                pendingUris.clear()
                pendingUris.addAll(uris)
            }
        }
        if (synchronized(pendingUris) { pendingUris.isEmpty() }) {
            _message.value = "Phone tapped. Choose files, then send to it."
            return
        }
        pendingTapTarget = advertisedName
        pendingDirection = direction
        val current = _session.value
        if (current == null || current.isTerminal) {
            startSession(
                phase = TransferSession.Phase.HANDSHAKING,
                outgoing = true,
                direction = direction,
                fileName = "Preparing files…",
                deviceName = advertisedName,
                total = 0L
            )
        }
        _message.value = "Phone tapped — connecting…"
        startDiscovery(context)
    }

    /**
     * Sending side of a tap when Kineto is not open: the tap already told us which
     * phone answered, so queue the files and connect without any UI step.
     */
    @Synchronized
    fun startTapSend(
        context: Context,
        advertisedName: String,
        uris: List<Uri>,
        direction: TransferFlowDirection
    ): Boolean {
        if (uris.isEmpty()) {
            _message.value = "Nothing to send."
            return false
        }
        synchronized(pendingUris) {
            pendingUris.clear()
            pendingUris.addAll(uris)
        }
        pendingDirection = direction
        pendingTapTarget = advertisedName
        startSession(
            phase = TransferSession.Phase.HANDSHAKING,
            outgoing = true,
            direction = direction,
            fileName = "Preparing files…",
            deviceName = advertisedName,
            total = 0L
        )
        _message.value = "Phone tapped — connecting…"
        startDiscovery(context)
        return true
    }

    /** Sending side of a tap over Wi-Fi: the beacon already carried the receiver's address. */
    fun startTapSendLan(
        context: Context,
        peer: LanPeer,
        uris: List<Uri>,
        direction: TransferFlowDirection
    ): Boolean {
        if (uris.isEmpty()) {
            _message.value = "Nothing to send."
            return false
        }
        sendOverLan(context, peer, uris, direction)
        return true
    }

    /** Human name of this phone, shared with the hero card and the tap activity. */
    fun localDeviceName(): String = localBaseName()

    /** The window reports visibility so the overlay only draws above other apps. */
    fun setAppVisible(visible: Boolean) {
        appVisible = visible
        if (visible) OverlayHudService.dismiss(appContext)
    }

    private fun matchesTapTarget(found: String, target: String): Boolean {
        if (found.equals(target, ignoreCase = true)) return true
        val foundBase = found.substringBeforeLast(' ', found)
        val targetBase = target.substringBeforeLast(' ', target)
        return foundBase.equals(targetBase, ignoreCase = true)
    }

    private fun restartAdvertising(context: Context) {
        client(context) ?: return
        stopAdvertising()
        startAdvertising(context)
    }

    // ------------------------------------------------------------------ session

    private fun startSession(
        phase: TransferSession.Phase,
        outgoing: Boolean,
        direction: TransferFlowDirection,
        fileName: String,
        deviceName: String?,
        total: Long
    ): Long {
        sessionId = System.nanoTime()
        _session.value = TransferSession(
            id = sessionId,
            phase = phase,
            direction = direction,
            outgoing = outgoing,
            fileName = fileName,
            deviceName = deviceName,
            bytes = 0L,
            total = total
        )
        if (phase == TransferSession.Phase.HANDSHAKING) {
            clearSessionTimeout()
            armSessionTimeout(sessionId)
        } else {
            clearSessionTimeout()
            if (phase == TransferSession.Phase.FLOWING) armFlowTimeout(sessionId)
        }
        val overlayAllowed = appContext?.let {
            AppPreferences.ensureLoaded(it)
            AppPreferences.overlayAnimation.value
        } ?: false
        appContext?.let {
            // The notification shows progress on both phones, even when the app is open.
            NearbyTransferService.startIfPermitted(it)
            if (!appVisible && overlayAllowed) {
                // Keep the process alive while the HUD sits above another app.
                OverlayHudService.showIfAllowed(it)
            }
        }
        return sessionId
    }

    private fun updateSessionFrom(transfer: Transfer, bytes: Long, total: Long) {
        val existing = _session.value
        // A session that already completed or failed must not be revived by a late
        // progress callback from a payload that was still in flight.
        if (existing != null && existing.isTerminal) return
        val sendBatch = sendBatchByPayload[transfer.payloadId]
        val receiveBatch = receiveBatchByPayload[transfer.payloadId]
        val batchSessionId = sendBatch?.sessionId ?: receiveBatch?.sessionId
        val batchTotalBytes = sendBatch?.totalBytes ?: receiveBatch?.totalBytes ?: 0L
        val batchBaseBytes = sendBatch?.baseBytes ?: receiveBatch?.baseBytes ?: 0L
        if (batchSessionId != null && existing != null && existing.id == batchSessionId) {
            val resolvedTotal = if (batchTotalBytes > 0L) {
                batchTotalBytes
            } else if (total > 0L) {
                total
            } else {
                transfer.totalBytes
            }
            val aggregate = batchBaseBytes + bytes
            clearSessionTimeout()
            _session.value = existing.copy(
                phase = TransferSession.Phase.FLOWING,
                direction = transfer.flowDirection,
                bytes = if (resolvedTotal > 0L) {
                    aggregate.coerceAtMost(resolvedTotal)
                } else {
                    aggregate
                },
                total = resolvedTotal
            )
            armFlowTimeout(existing.id)
            return
        }

        val resolvedTotal = if (total > 0L) total else transfer.totalBytes
        val outgoing = transfer.direction == Direction.SEND
        if (existing == null ||
            existing.fileName != transfer.fileName ||
            existing.outgoing != outgoing
        ) {
            startSession(
                phase = TransferSession.Phase.FLOWING,
                outgoing = outgoing,
                direction = transfer.flowDirection,
                fileName = transfer.fileName,
                deviceName = _connectedDevice.value,
                total = resolvedTotal
            )
            _session.value = _session.value?.copy(bytes = bytes)
            return
        }
        clearSessionTimeout()
        _session.value = existing.copy(
            phase = TransferSession.Phase.FLOWING,
            direction = transfer.flowDirection,
            bytes = bytes,
            total = resolvedTotal
        )
        armFlowTimeout(existing.id)
    }

    private fun finishSession(completed: Boolean, sessionId: Long? = null) {
        val existing = _session.value ?: return
        if (sessionId != null && existing.id != sessionId) return
        if (existing.isTerminal) return
        clearSessionTimeout()
        _session.value = existing.copy(
            phase = if (completed) TransferSession.Phase.COMPLETED else TransferSession.Phase.FAILED,
            bytes = if (completed) existing.total else existing.bytes
        )
    }

    /**
     * A connection that never completes used to leave HANDSHAKING forever, which also
     * kept TapShareActivity's transparent window alive. Fail the session explicitly.
     */
    private fun armSessionTimeout(id: Long) {
        val timeout = Runnable {
            sessionTimeout = null
            val current = _session.value
            if (current != null && current.id == id &&
                current.phase == TransferSession.Phase.HANDSHAKING
            ) {
                failSession("The transfer did not start. Move the phones closer and try again.")
            }
        }
        sessionTimeout = timeout
        mainHandler.postDelayed(timeout, HANDSHAKE_TIMEOUT_MS)
    }

    /**
     * Nearby sends progress updates several times per second. A long silence means the
     * other phone stopped responding, so fail instead of leaving the HUD and the
     * progress notification spinning forever.
     */
    private fun armFlowTimeout(id: Long) {
        flowTimeout?.let { mainHandler.removeCallbacks(it) }
        val timeout = Runnable {
            flowTimeout = null
            val current = _session.value
            if (current != null && current.id == id &&
                current.phase == TransferSession.Phase.FLOWING
            ) {
                failSession("The transfer stopped responding. Move the phones closer and try again.")
            }
        }
        flowTimeout = timeout
        mainHandler.postDelayed(timeout, FLOW_TIMEOUT_MS)
    }

    private fun clearSessionTimeout() {
        sessionTimeout?.let { mainHandler.removeCallbacks(it) }
        sessionTimeout = null
        flowTimeout?.let { mainHandler.removeCallbacks(it) }
        flowTimeout = null
    }

    private fun failSession(message: String) {
        _message.value = message
        clearSessionTimeout()
        clearPending()
        pendingConnectEndpoint = null
        pendingTapTarget = null
        stopDiscovery()

        // sendSources also covers payloads that were opened but not queued yet.
        (sendSources.keys + sendBatchByPayload.keys).toSet().forEach {
            releaseSendPayload(it)
        }
        sendSources.clear()
        sendBatchByPayload.clear()
        receivedPayloads.clear()
        receiveBatchByPayload.clear()
        synchronized(receivedMeta) { receivedMeta.clear() }
        currentSendBatch = null
        currentReceiveBatch = null

        _transfers.value = _transfers.value.map {
            if (it.state == State.ACTIVE) it.copy(state = State.FAILED) else it
        }
        val current = _session.value
        if (current != null && !current.isTerminal) {
            _session.value = current.copy(phase = TransferSession.Phase.FAILED)
        }
    }

    fun dismissSession(id: Long) {
        if (_session.value?.id == id) {
            clearSessionTimeout()
            _session.value = null
            OverlayHudService.dismiss(appContext)
        }
    }

    private class ReceivedMeta(
        val name: String,
        val size: Long,
        val direction: TransferFlowDirection,
        val count: Int = 1,
        val batchTotal: Long = 0L
    )

    private fun metaPayload(
        name: String,
        size: Long,
        direction: TransferFlowDirection,
        index: Int,
        count: Int,
        batchTotal: Long
    ): ByteArray = JSONObject()
        .put("n", name)
        .put("s", size)
        .put("d", direction.wire)
        .put("i", index)
        .put("c", count)
        .put("t", batchTotal)
        .toString()
        .toByteArray(Charsets.UTF_8)

    private fun parseMeta(text: String): ReceivedMeta? {
        if (text.startsWith(NAME_PREFIX)) {
            return ReceivedMeta(
                name = text.removePrefix(NAME_PREFIX).ifBlank { "received-file" },
                size = 0L,
                direction = TransferFlowDirection.Default
            )
        }
        return runCatching {
            val json = JSONObject(text)
            ReceivedMeta(
                name = json.optString("n").ifBlank { "received-file" },
                size = json.optLong("s", 0L),
                direction = TransferFlowDirection.fromWire(json.optString("d")),
                count = json.optInt("c", 1).coerceAtLeast(1),
                batchTotal = json.optLong("t", 0L)
            )
        }.getOrNull()
    }

    private fun releaseSendPayload(payloadId: Long) {
        openDescriptors.remove(payloadId)?.let { runCatching { it.close() } }
        tempFiles.remove(payloadId)?.let { runCatching { it.delete() } }
    }

    private fun markQueuedSent(uri: Uri) {
        val item = TransferQueueRepository.queue.value.firstOrNull { it.contentUri == uri }
        if (item != null) TransferQueueRepository.markCompleted(item.id)
    }

    private fun statusCode(error: Throwable): Int =
        (error as? ApiException)?.statusCode
            ?: error.cause?.let { (it as? ApiException)?.statusCode }
            ?: -1

    private fun describe(error: Throwable): String {
        val code = statusCode(error)
        // Play services surfaces radio and permission problems as numeric codes, which
        // meant nothing to the user. Name the switch that actually fixes each one.
        return when (code) {
            // STATUS_RADIO_ERROR: Bluetooth or the Location service is off.
            8007 -> "Turn on Bluetooth and Location, then try again"
            // MISSING_PERMISSION_ACCESS_COARSE_LOCATION: Location is off or denied.
            8034 -> "Allow Location for Kineto (and turn Location on) to find phones"
            else -> {
                val text = error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
                if (code > 0) "$text (code $code)" else text
            }
        }
    }

    private fun readMetadata(context: Context, uri: Uri): Pair<String, Long> {
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "file"
        var size = 0L
        try {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIndex >= 0 && !cursor.isNull(nameIndex)) {
                        cursor.getString(nameIndex)?.let { name = it }
                    }
                    val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                        size = cursor.getLong(sizeIndex)
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not read metadata for $uri", e)
        }
        return name to size
    }

    private fun incognitoNow(): Boolean {
        val context = appContext ?: return AppPreferences.incognitoMode.value
        return AppPreferences.isIncognito(context)
    }

    @Synchronized
    private fun upsertTransfer(transfer: Transfer) {
        // Tag the row when it starts under Incognito, so finishing it leaves no history
        // even if the user turns Incognito off while the transfer is still running.
        val flagged = if (incognitoNow() && !transfer.incognito) {
            transfer.copy(incognito = true)
        } else {
            transfer
        }
        if (flagged.incognito && flagged.state != State.ACTIVE) return
        val current = _transfers.value
        _transfers.value = if (current.any { it.payloadId == flagged.payloadId }) {
            current.map { if (it.payloadId == flagged.payloadId) flagged else it }
        } else {
            current + flagged
        }
    }

    @Synchronized
    private fun updateTransfer(payloadId: Long, block: (Transfer) -> Transfer) {
        var becameTerminal = false
        var finished: Transfer? = null
        val updated = ArrayList<Transfer>(_transfers.value.size)
        for (item in _transfers.value) {
            if (item.payloadId != payloadId) {
                updated.add(item)
                continue
            }
            var next = block(item)
            if (next.state == State.ACTIVE) {
                val now = SystemClock.elapsedRealtime()
                val sample = transferSamples[payloadId]
                if (sample == null || now - sample.first >= 200L) {
                    if (sample != null) {
                        val dt = now - sample.first
                        val delta = next.bytesTransferred - sample.second
                        if (dt > 0L && delta > 0L) {
                            val instant = delta * 1000L / dt
                            val speed = if (item.speedBps <= 0L) {
                                instant
                            } else {
                                (item.speedBps * 2L + instant) / 3L
                            }
                            val eta = if (next.totalBytes > 0L && speed > 0L) {
                                (next.totalBytes - next.bytesTransferred).coerceAtLeast(0L) *
                                    1000L / speed
                            } else {
                                0L
                            }
                            next = next.copy(speedBps = speed, etaSeconds = eta)
                        }
                    }
                    transferSamples[payloadId] = now to next.bytesTransferred
                } else if (item.speedBps > 0L) {
                    next = next.copy(speedBps = item.speedBps, etaSeconds = item.etaSeconds)
                }
            } else {
                transferSamples.remove(payloadId)
            }
            if (item.state == State.ACTIVE && next.state != State.ACTIVE) {
                if (next.incognito) {
                    // Active rows still show progress; finished incognito rows just vanish.
                    continue
                }
                becameTerminal = true
                finished = next
            }
            updated.add(next)
        }
        _transfers.value = updated
        if (becameTerminal) persistHistory()
        val done = finished
        val ctx = appContext
        if (done != null && done.state == State.DONE && ctx != null && !done.incognito) {
            val sent = done.direction == Direction.SEND
            val uri = if (sent) done.sourceUri else done.savedUri
            val now = System.currentTimeMillis()
            HistoryStore.add(
                ctx,
                HistoryStore.Entry(
                    id = "nearby-$payloadId-${now}",
                    name = done.fileName,
                    mimeType = NearbyFileStore.mimeFor(done.fileName),
                    sizeBytes = done.totalBytes.coerceAtLeast(done.bytesTransferred),
                    direction = if (sent) HistoryStore.DIR_SENT else HistoryStore.DIR_RECEIVED,
                    transport = if (!done.peerHost.isNullOrBlank()) "Wi-Fi" else "Nearby",
                    at = now,
                    status = if (sent) QueuedItem.STATUS_SENT else QueuedItem.STATUS_RECEIVED,
                    uri = uri?.toString().orEmpty(),
                    path = uri?.path ?: done.fileName
                )
            )
        }
    }
}
