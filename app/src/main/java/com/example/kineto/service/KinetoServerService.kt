package com.example.kineto.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.kineto.MainActivity
import com.example.kineto.clipboard.ClipboardHandoff
import com.example.kineto.model.QueuedItem
import com.example.kineto.nearby.NearbyFileStore
import com.example.kineto.nearby.NearbyTransferManager
import com.example.kineto.network.LanDiscovery
import com.example.kineto.network.LanInbox
import com.example.kineto.network.NetworkMonitor
import com.example.kineto.network.UsbLink
import com.example.kineto.prefs.AppPreferences
import com.example.kineto.privacy.PrivacyControls
import com.example.kineto.repository.HistoryStore
import com.example.kineto.repository.PlaybackStore
import com.example.kineto.repository.TransferQueueRepository
import com.example.kineto.transfer.ByteRange
import com.example.kineto.transfer.TransferFormat
import com.example.kineto.transfer.TransferRateWindow
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.origin
import io.ktor.server.request.httpMethod
import io.ktor.server.request.receiveChannel
import io.ktor.server.request.receiveText
import io.ktor.server.request.uri
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondOutputStream
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.response.respondTextWriter
import io.ktor.server.routing.get
import io.ktor.server.routing.head
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.utils.io.jvm.javaio.toInputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.URLEncoder
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Date
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

/**
 * Foreground service that hosts the Ktor HTTP server used to move files between the
 * phone and a PC.
 *
 * Listens on 0.0.0.0:8080. Every API call must carry the session PIN shown in the app.
 * GET / serves the zero-install web UI from assets/index.html.
 *
 * Endpoints:
 *   GET  /                      web UI
 *   GET  /api/files?pin=        queue as JSON (supports If-None-Match / 304)
 *   GET  /api/download/{id}     stream one file to the PC
 *   GET  /api/stream?id=&pin=   play one file in the PC browser (HTTP 206 ranges)
 *   POST /api/upload?pin=&name= save one uploaded file to Downloads/Kineto
 *   POST /api/clear?pin=        empty the queue
 */
class KinetoServerService : Service() {

    companion object {
        private const val TAG = "KinetoServerService"

        const val PORT = 8080

        const val ACTION_START = "com.example.kineto.service.action.START"
        const val ACTION_STOP = "com.example.kineto.service.action.STOP"
        const val ACTION_STOP_TRANSFER = "com.example.kineto.service.action.STOP_TRANSFER"
        const val ACTION_TURN_OFF_RECEIVING = "com.example.kineto.service.action.TURN_OFF_RECEIVING"
        const val EXTRA_ALLOW_PC = "com.example.kineto.service.extra.ALLOW_PC"
        private const val ACTION_TETHER_STATE_CHANGED = "android.net.conn.TETHER_STATE_CHANGED"

        private const val ASSET_INDEX_HTML = "index.html"

        private const val MANIFEST_JSON =
            "{\"name\":\"Kineto\",\"short_name\":\"Kineto\"," +
                "\"start_url\":\"/\",\"scope\":\"/\",\"display\":\"standalone\"," +
                "\"background_color\":\"#090c10\",\"theme_color\":\"#0284c7\"," +
                "\"icons\":[{\"src\":\"/apple-touch-icon.png\",\"sizes\":\"180x180\"," +
                "\"type\":\"image/png\",\"purpose\":\"any\"}]}"
        private const val BUFFER_SIZE = 1024 * 1024

        /** Small chunks keep the first frame of a video quick to arrive. */
        private const val STREAM_BUFFER_SIZE = 64 * 1024
        const val HTTPS_PORT = 8443

        /** Held while the server runs, so playback survives a screen-off phone. */
        private const val WAKE_LOCK_TAG = "Kineto:ServerWakeLock"
        private const val WIFI_LOCK_TAG = "Kineto:WifiLock"
        private const val WAKE_LOCK_TIMEOUT_MS = 2L * 60 * 60 * 1000
        private const val CERT_ALIAS = "kineto_local"
        private const val KEY_FILE = "kineto_key.p12"
        private const val KEY_PASSWORD = "kineto_local_key"
        private const val FINGERPRINT_ALGORITHM = "SHA-256"

        /** How often the receive animation may be updated while bytes flow. */
        private const val PROGRESS_INTERVAL_MS = 100L
        private const val MAX_UPLOAD_NAME_RETRIES = 20
        private const val MAX_FAILED_ATTEMPTS = 5
        private const val BASE_LOCKOUT_MS = 30_000L
        private const val MAX_LOCKOUT_MS = 5 * 60_000L
        private const val MAX_UPLOAD_BYTES = 16L * 1024 * 1024 * 1024
        private const val MIN_FREE_AFTER_UPLOAD_BYTES = 64L * 1024 * 1024
        private const val IDLE_CHECK_INTERVAL_MS = 30_000L
        private const val STOP_GRACE_MS = 20_000L
        private const val POST_OFFER_GRACE_MS = 30_000L

        @Volatile
        private var startInProgress = false

        @Volatile
        private var serviceBusy = false

        @Volatile
        private var runningInstance: KinetoServerService? = null

        /** Hard stop for a single PC upload/download or phone-to-phone receive route. */
        private const val PEER_RECEIVE_MAX_MS = 31 * 60_000L

        /** Asks the running service to cancel its active upload or download. */
        fun cancelActiveTransfer(context: Context) {
            val app = context.applicationContext
            if (!LanInbox.serverListening) return
            val intent = Intent(app, KinetoServerService::class.java)
                .setAction(ACTION_STOP_TRANSFER)
            runCatching { app.startService(intent) }
                .onFailure { Log.w(TAG, "Could not cancel the active transfer") }
        }

        /** True while the running server has a transfer or a keep-alive window. */
        fun hasActiveWork(): Boolean =
            runningInstance?.let { it.isBusyNow() || it.activeTransfer != null } ?: false

        /** True while the server owns an incoming transfer (PC upload or phone send). */
        fun isReceivingTransfer(): Boolean =
            runningInstance?.activeTransfer?.let { !it.outgoing } == true

        /** Re-posts the current notification from the single owner (Universal Refresh). */
        fun resyncNotification() {
            runningInstance?.forceResyncNotification()
        }

        /** Rebinds Ktor only when the LAN/USB address set changed. */
        fun refreshNetworkBinding(): Boolean =
            runningInstance?.rebindIfNetworkChanged() ?: false

        /** Turns the PC server on. Phone-to-phone receiving is not changed. */
        fun startPc(context: Context) {
            val app = context.applicationContext
            TransferQueueRepository.setServerRunning(true)
            val intent = Intent(app, KinetoServerService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_ALLOW_PC, true)
            try {
                ContextCompat.startForegroundService(app, intent)
            } catch (e: Exception) {
                Log.w(TAG, "Could not start PC server", e)
                TransferQueueRepository.setServerRunning(false)
            }
        }

        /** Live phone name for the PC page, with a safe fallback. */
        fun deviceDisplayName(context: Context): String {
            AppPreferences.ensureLoaded(context)
            return AppPreferences.displayName(context).trim()
                .ifBlank { Build.MODEL?.trim().orEmpty() }
                .ifBlank { "Android device" }
        }

        private const val USB_PROMPT_NOTIFICATION_ID = 1002
        private const val CHANNEL_USB_ID = "kineto_usb_tether"

        @Volatile
        private var usbPromptShown = false

        /** Shows one notification that asks the user to enable USB tethering. */
        fun notifyUsbTetherPrompt(context: Context, force: Boolean = false) {
            if (usbPromptShown && !force) return
            usbPromptShown = true
            val app = context.applicationContext
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                // Silent, low-importance channel so a USB event cannot beep during an
                // NFC tap-to-share window.
                val channel = NotificationChannel(
                    CHANNEL_USB_ID,
                    "Kineto USB tethering",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Asks to turn on USB tethering for the wired server"
                    setSound(null, null)
                    enableVibration(false)
                }
                val manager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                manager.createNotificationChannel(channel)
            }
            val openTethering = PendingIntent.getActivity(
                app,
                2,
                Intent("android.settings.TETHER_SETTINGS")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val retry = PendingIntent.getBroadcast(
                app,
                3,
                Intent(app, com.example.kineto.discovery.UsbTetherRetryReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(app, CHANNEL_USB_ID)
                .setSmallIcon(com.example.kineto.R.drawable.ic_stat_kineto)
                .setColor(0xFFFFFFFF.toInt())
                .setContentTitle("Turn on USB tethering")
                .setContentText("USB connected. Enable USB tethering to use the wired server.")
                .setContentIntent(openTethering)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .addAction(android.R.drawable.stat_notify_sync, "Retry wired server", retry)
                .build()
            try {
                NotificationManagerCompat.from(app).notify(USB_PROMPT_NOTIFICATION_ID, notification)
            } catch (e: SecurityException) {
                Log.w(TAG, "No notification permission for the USB prompt", e)
            }
        }

        /** Removes the USB tethering prompt. */
        fun clearUsbTetherPrompt(context: Context) {
            if (!usbPromptShown) return
            usbPromptShown = false
            runCatching {
                NotificationManagerCompat.from(context.applicationContext)
                    .cancel(USB_PROMPT_NOTIFICATION_ID)
            }
        }

        /** Turns the PC server off. Phone-to-phone receiving is not changed. */
        fun stopPc(context: Context) {
            val app = context.applicationContext
            TransferQueueRepository.setServerRunning(false)
            val intent = Intent(app, KinetoServerService::class.java)
                .setAction(ACTION_STOP)
            try {
                ContextCompat.startForegroundService(app, intent)
            } catch (e: Exception) {
                Log.w(TAG, "Could not stop PC server", e)
                if (!NearbyTransferManager.isAdvertising.value) {
                    runCatching {
                        app.stopService(Intent(app, KinetoServerService::class.java))
                    }
                }
            }
        }

        /** Stops the HTTP service when neither the PC server nor receiving needs it. */
        fun stopIfUnused(context: Context) {
            if (TransferQueueRepository.serverRunning.value) return
            if (NearbyTransferManager.isAdvertising.value) return
            if (LanInbox.hasActiveOffers() || runningInstance?.isBusyNow() == true) {
                runningInstance?.deferStopIfUnused()
                return
            }
            val app = context.applicationContext
            if (!LanInbox.serverListening) {
                if (startInProgress) return
                runCatching { app.stopService(Intent(app, KinetoServerService::class.java)) }
                return
            }
            val intent = Intent(app, KinetoServerService::class.java)
                .setAction(ACTION_STOP)
            try {
                ContextCompat.startForegroundService(app, intent)
            } catch (e: Exception) {
                Log.w(TAG, "Could not stop unused server", e)
                runCatching { app.stopService(Intent(app, KinetoServerService::class.java)) }
            }
        }
    }

    private class AttemptState {
        var failures = 0
        var blockedUntil = 0L
    }

    /** Wrong-PIN throttling, keyed by client address. */
    private val failedAttempts = ConcurrentHashMap<String, AttemptState>()

    private class ActiveTransfer(
        val name: String,
        val outgoing: Boolean,
        val totalBytes: Long,
        val queueItemId: String? = null,
        val peerReceive: Boolean = false,
        val notificationKey: String = "",
        val senderName: String = ""
    ) {
        /** Set once when this transfer finishes, so a retry or finally block cannot finish twice. */
        val finished = java.util.concurrent.atomic.AtomicBoolean(false)

        @Volatile
        var cancelled = false

        @Volatile
        var bytes = 0L

        @Volatile
        var speedBps = 0L

        @Volatile
        var etaSeconds = 0L

        @Volatile
        var completed = false

        @Volatile
        var failed = false

        val rate = TransferRateWindow()

        @Volatile
        var lastQueuePush = 0L
    }

    /** A file uploaded from the PC and saved on the phone, ready to show in the PC list. */
    private data class SavedUpload(
        val name: String,
        val uri: Uri,
        val sizeBytes: Long
    )

    /** Home-screen icon, drawn once on the phone so the page needs no image file. */
    private val iconPng: ByteArray by lazy { buildIconPng() }

    private var stopServerAction: (() -> Unit)? = null
    private val receivingStopGuard = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile
    private var tlsRelay: TlsRelay? = null
    private var indexHtml: String = "<h1>Kineto</h1><p>Web UI not available.</p>"
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var notificationJob: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var connectivityManager: ConnectivityManager? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var usbReceiver: BroadcastReceiver? = null
    private var pcLinkWasActive = false

    @Volatile
    private var activeTransfer: ActiveTransfer? = null

    private val activeTransferLock = Any()

    private val transferSeq = java.util.concurrent.atomic.AtomicLong(0L)

    private val activeWorkCount = java.util.concurrent.atomic.AtomicInteger(0)

    @Volatile
    private var keepAliveUntil = 0L

    @Volatile
    private var deferredStop = false
    private var deferredStopJob: Job? = null

    @Volatile
    private var lastLockRenewAt = 0L

    /** The port the HTTP server is really bound to. Falls back if 8080 is busy. */
    @Volatile
    private var httpPort: Int = PORT

    /** Address signature the current server binding and TLS certificate were made for. */
    @Volatile
    private var boundAddressSignature: String = ""

    @Volatile
    private var lastProgressNotify = 0L

    /** Elapsed time of the last authorized PC request; drives the idle auto-stop. */
    @Volatile
    private var lastActivityMs = 0L

    private var idleJob: Job? = null

    /** Set when the user opened the PC tab or started the server by hand. */
    @Volatile
    private var pcAllowedManually = false

    private var sslContext: SSLContext? = null
    private var certificateFingerprint: String? = null
    private var keyStore: KeyStore? = null

    override fun onCreate() {
        super.onCreate()
        runningInstance = this
        ReceiverNotifications.ensureChannel(this, ReceiverNotifications.Slot.SERVER)
        AppPreferences.ensureLoaded(this)
        // Wipe Incognito leftovers before the queue or history loads from disk.
        PrivacyControls.ensureIncognitoCleanup(this)
        ServerAuth.pruneStored(this)
        TransferQueueRepository.init(this)
        indexHtml = loadAsset(ASSET_INDEX_HTML)
            ?: "<h1>Kineto</h1><p>Web UI not available.</p>"
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return when (intent?.action) {
            ACTION_STOP -> {
                if (stopServerAction == null) {
                    // The service was not running. Enter the foreground briefly so a
                    // startForegroundService() call from a tile or the app never crashes.
                    pcAllowedManually = false
                    TransferQueueRepository.setServerRunning(false)
                    enterForeground()
                    stopForeground(true)
                    stopSelf()
                } else {
                    stopPcServer()
                }
                START_NOT_STICKY
            }
            ACTION_STOP_TRANSFER -> {
                if (stopServerAction == null) {
                    stopSelf()
                } else {
                    cancelActiveTransfer()
                }
                START_NOT_STICKY
            }
            ACTION_TURN_OFF_RECEIVING -> {
                stopReceivingSafely()
                START_NOT_STICKY
            }
            ACTION_START -> {
                deferredStop = false
                deferredStopJob?.cancel()
                deferredStopJob = null
                if (intent.getBooleanExtra(EXTRA_ALLOW_PC, false)) {
                    pcAllowedManually = true
                    TransferQueueRepository.setServerRunning(true)
                }
                startServer()
                updateNotification()
                // Never let the system restart the server on its own after a kill.
                START_NOT_STICKY
            }
            else -> {
                // A restart with no action must not bring the server back by itself.
                stopSelf()
                START_NOT_STICKY
            }
        }
    }

        /** Enters the foreground with the fixed ID and records the posted key. */
    private fun enterForeground() {
        startForeground(ReceiverNotifications.SERVER_NOTIFICATION_ID, buildNotification())
        ReceiverNotifications.noteForeground(ReceiverNotifications.Slot.SERVER, notificationKey())
    }

    private fun startServer() {
        // Enter the foreground immediately so Android does not kill the service.
        enterForeground()

        if (stopServerAction != null) return

        startInProgress = true
        deferredStop = false
        serviceBusy = false
        keepAliveUntil = 0L
        activeWorkCount.set(0)
        failedAttempts.clear()
        TransferQueueRepository.setTlsError(null)
        lastActivityMs = SystemClock.elapsedRealtime()
        releaseLocks()

        try {
            // Bind every interface (0.0.0.0), never localhost, so a PC on the same
            // Wi-Fi or hotspot can reach the page. Use 8080 when free, else the next
            // free port, and publish the real port everywhere.
            val port = chooseHttpPort()
            val httpServer = embeddedServer(CIO, host = LanInbox.LISTEN_HOST, port = port) {
                configureRoutes()
            }
            httpServer.start(wait = false)
            httpPort = port
            stopServerAction = { httpServer.stop(500, 1500) }
            startInProgress = false
            LanInbox.noteServerStarted(port)
            boundAddressSignature = networkSignature()
            // mDNS must advertise the real bound port, including after a fallback.
            LanDiscovery.refreshAdvertisement()

            // Both listeners stay up: the switch only chooses which link the PC
            // should open, so changing it needs no restart.
            if (AppPreferences.useHttpsFor(this)) {
                val tlsReady = ensureCertificate() && startHttpsRelay()
                if (!tlsReady) {
                    Log.e(TAG, "HTTPS is on but TLS did not start; stopping instead of serving http://")
                    TransferQueueRepository.setTlsError(
                        "HTTPS did not start. Tap Start to try again, or turn off Use HTTPS in Settings."
                    )
                    stopServer(force = true)
                    return
                }
            }

            acquireLocks()
            if (pcAllowedManually) TransferQueueRepository.setServerRunning(true)
            startPcLinkWatch()
            Log.d(
                TAG,
                "Server started on ${LanInbox.LISTEN_HOST}:$port " +
                    "(https=${AppPreferences.useHttpsFor(this)}, tls=${tlsRelay != null})"
            )
            observePin()
            observeNetwork()
            startIdleWatch()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start server", e)
            startInProgress = false
            LanInbox.noteServerStopped()
            TransferQueueRepository.setServerRunning(false)
            stopForeground(true)
            stopSelf()
        }
    }

    /** Returns 8080 when free, else the next free port up to 8089. */
    private fun chooseHttpPort(): Int {
        for (port in PORT until PORT + 10) {
            try {
                ServerSocket().use { probe ->
                    probe.reuseAddress = true
                    probe.bind(InetSocketAddress(LanInbox.LISTEN_HOST, port))
                }
                if (port != PORT) Log.w(TAG, "Port $PORT is busy, using $port")
                return port
            } catch (_: Exception) {
                Log.w(TAG, "Port $port is busy")
            }
        }
        return PORT
    }

    /** Signature of the addresses the current server binding was prepared for. */
    private fun networkSignature(): String {
        val status = runCatching { NetworkMonitor(this).currentStatus() }.getOrNull()
        val addresses = localAddresses().sorted().joinToString(",")
        return "${status?.ipAddress.orEmpty()}|${status?.interfaceName.orEmpty()}|" +
            "${status?.isUsbTethering}|$addresses"
    }

    /**
     * Re-checks the LAN/USB address. When it changed and no work is active, Ktor is
     * stopped and bound again so TLS and the notification carry the new address.
     */
    private fun rebindIfNetworkChanged(): Boolean {
        if (stopServerAction == null) return false
        val signature = networkSignature()
        if (signature == boundAddressSignature) {
            updateNotification()
            return false
        }
        if (isBusyNow() || activeTransfer != null) {
            updateNotification()
            return false
        }
        // Re-check under the lifecycle lock so a transfer cannot start halfway through
        // a rebind and get silently dropped.
        val canRebind = synchronized(activeTransferLock) {
            activeTransfer == null && !isBusyNow()
        }
        if (!canRebind) {
            updateNotification()
            return false
        }
        Log.d(TAG, "Network address changed; rebinding server")
        deferredStop = false
        deferredStopJob?.cancel()
        deferredStopJob = null
        startInProgress = false
        serviceBusy = false
        try {
            stopServerAction?.invoke()
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping server before rebind", e)
        }
        stopServerAction = null
        try {
            tlsRelay?.stop()
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping the HTTPS relay before rebind", e)
        }
        tlsRelay = null
        sslContext = null
        certificateFingerprint = null
        notificationJob?.cancel()
        notificationJob = null
        stopIdleWatch()
        stopObservingNetwork()
        stopPcLinkWatch()
        // If a route raced in before the listener closed, fail it explicitly instead of
        // clearing activeTransfer without a terminal notification.
        failActiveTransfer("The network changed before the transfer finished.")
        releaseLocks()
        LanInbox.noteServerStopped()
        startServer()
        return true
    }

    /**
     * Starts TLS in front of the working HTTP server. Ktor 2.3.6 CIO cannot serve
     * HTTPS, so a small relay ends TLS on port 8443 and forwards to 127.0.0.1:8080.
     */
    private fun startHttpsRelay(): Boolean {
        if (tlsRelay != null) return true
        val context = sslContext ?: return false
        return try {
            val relay = TlsRelay(context, HTTPS_PORT, httpPort)
            relay.start(serviceScope)
            tlsRelay = relay
            Log.d(TAG, "HTTPS relay started on port $HTTPS_PORT")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start the HTTPS relay", e)
            false
        }
    }

    /** Keeps the notification in sync when the PIN is regenerated. */
    private fun observePin() {
        notificationJob?.cancel()
        notificationJob = serviceScope.launch {
            TransferQueueRepository.sessionPin.collect {
                // A new PIN clears the miss counts but keeps active lockouts, so a
                // rotated PIN cannot be guessed at once from the same address.
                failedAttempts.values.forEach { state ->
                    synchronized(state) { state.failures = 0 }
                }
                updateNotification()
            }
        }
    }

    /**
     * The PC URL changes when USB tethering or Wi-Fi comes up. Refresh the notification
     * on network changes instead of only when the PIN is regenerated.
     */
    private fun observeNetwork() {
        if (networkCallback != null) return
        val manager = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                updateNotification()
                refreshTileSubtitles()
            }

            override fun onLost(network: Network) {
                updateNotification()
                refreshTileSubtitles()
            }

            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities
            ) {
                updateNotification()
                refreshTileSubtitles()
            }
        }
        try {
            manager.registerDefaultNetworkCallback(callback)
            connectivityManager = manager
            networkCallback = callback
        } catch (e: Exception) {
            Log.w(TAG, "Could not observe network changes", e)
        }
    }

    private fun refreshTileSubtitles() {
        com.example.kineto.discovery.ServerTileService.requestRefresh(applicationContext)
        com.example.kineto.discovery.VisibilityTileService.requestRefresh(applicationContext)
    }

    private fun stopObservingNetwork() {
        val callback = networkCallback ?: return
        try {
            connectivityManager?.unregisterNetworkCallback(callback)
        } catch (_: Exception) {
        }
        networkCallback = null
        connectivityManager = null
    }

    /**
     * Stops the PC server after the configured idle window when no file transfer is
     * running and no browser request arrived. Only a manually started PC server is
     * stopped; phone-to-phone receiving keeps its own lifecycle.
     */
    private fun startIdleWatch() {
        idleJob?.cancel()
        idleJob = serviceScope.launch {
            while (isActive) {
                delay(IDLE_CHECK_INTERVAL_MS)
                val minutes = AppPreferences.idleStopMinutesFor(this@KinetoServerService)
                if (minutes <= 0) continue
                if (!pcAllowedManually) continue
                if (isBusyNow()) continue
                if (lastActivityMs <= 0L) continue
                val idleFor = SystemClock.elapsedRealtime() - lastActivityMs
                if (idleFor >= minutes * 60_000L) {
                    Log.d(TAG, "PC server idle for $minutes min, stopping")
                    stopPcServer()
                    break
                }
            }
        }
    }

    private fun stopIdleWatch() {
        idleJob?.cancel()
        idleJob = null
    }

    /**
     * Stops the server when the PC link goes away, even after the app screen is closed.
     * Only a real connected-to-disconnected change stops it, so a manual start on a
     * charger or on Wi-Fi is left alone.
     */
    private fun startPcLinkWatch() {
        if (usbReceiver != null) return
        pcLinkWasActive = isPcLinkActive()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val active = isPcLinkActive()
                val was = pcLinkWasActive
                pcLinkWasActive = active
                if (was && !active) {
                    Log.d(TAG, "PC link lost, stopping PC server")
                    stopPcServer()
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(UsbLink.ACTION_USB_STATE)
            addAction(ACTION_TETHER_STATE_CHANGED)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(receiver, filter)
            }
            usbReceiver = receiver
        } catch (e: Exception) {
            Log.w(TAG, "Could not watch the PC link", e)
        }
    }

    private fun stopPcLinkWatch() {
        val receiver = usbReceiver ?: return
        try {
            unregisterReceiver(receiver)
        } catch (_: Exception) {
        }
        usbReceiver = null
    }

    private fun isPcLinkActive(): Boolean {
        return UsbLink.isUsbTethering(this)
    }

    /**
     * Holds the CPU and the Wi-Fi radio awake while the server runs, so a PC keeps
     * playing a video after the phone screen turns off.
     */
    private fun acquireLocks() {
        try {
            val lock = wakeLock ?: (getSystemService(Context.POWER_SERVICE) as? PowerManager)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
                ?.apply { setReferenceCounted(false) }
                ?.also { wakeLock = it }
            if (lock != null) {
                // A non-ref-counted lock extends its timeout when acquired again.
                lock.acquire(WAKE_LOCK_TIMEOUT_MS)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not take the wake lock", e)
        }
        try {
            val lock = wifiLock ?: run {
                val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE)
                    as? WifiManager
                @Suppress("DEPRECATION")
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifi?.createWifiLock(mode, WIFI_LOCK_TAG)
                    ?.apply { setReferenceCounted(false) }
                    ?.also { wifiLock = it }
            }
            if (lock != null && !lock.isHeld) lock.acquire()
        } catch (e: Exception) {
            Log.w(TAG, "Could not take the Wi-Fi lock", e)
        }
    }

    /** Renews both transfer locks, including the wake-lock safety timeout. */
    private fun renewWakeLock() {
        acquireLocks()
    }

    /** Gives the battery back as soon as the server stops. */
    private fun releaseLocks() {
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (e: Exception) {
            Log.w(TAG, "Could not release the wake lock", e)
        }
        wakeLock = null
        try {
            wifiLock?.let { if (it.isHeld) it.release() }
        } catch (e: Exception) {
            Log.w(TAG, "Could not release the Wi-Fi lock", e)
        }
        wifiLock = null
    }

    /** Re-posts the current state on demand (Universal Refresh). */
    private fun forceResyncNotification() {
        ReceiverNotifications.resync(
            this,
            ReceiverNotifications.Slot.SERVER,
            notificationKey()
        ) { buildNotification() }
    }

    /** Stable content key so retries and duplicate callbacks cannot post the same state. */
    private fun notificationKey(): String {
        val transfer = activeTransfer
        val transferPart = if (transfer == null) {
            "none"
        } else {
            "${transfer.notificationKey}|${transfer.name}|${transfer.bytes}|" +
                "${transfer.totalBytes}|${transfer.completed}|${transfer.failed}"
        }
        val pc = TransferQueueRepository.serverRunning.value
        val pin = if (pc) TransferQueueRepository.sessionPin.value else ""
        val https = AppPreferences.useHttps(this) && tlsRelay != null
        val status = if (pc) runCatching { NetworkMonitor(this).currentStatus() }.getOrNull() else null
        val url = if (pc) {
            "${status?.ipAddress.orEmpty()}|${status?.isUsbTethering}|$https|" +
                "${certificateFingerprint.orEmpty()}|${if (https) HTTPS_PORT else httpPort}"
        } else {
            ""
        }
        return "$transferPart|$pc|$pin|$url"
    }

    private fun updateNotification() {
        ReceiverNotifications.post(
            this,
            ReceiverNotifications.Slot.SERVER,
            notificationKey()
        ) { buildNotification() }
    }

    private fun isBusyNow(): Boolean =
        activeWorkCount.get() > 0 ||
            SystemClock.elapsedRealtime() < keepAliveUntil ||
            LanInbox.hasActiveOffers()

    private fun keepAlive(ms: Long = STOP_GRACE_MS) {
        val until = SystemClock.elapsedRealtime() + ms
        if (until > keepAliveUntil) keepAliveUntil = until
        serviceBusy = isBusyNow()
        renewWakeLock()
    }

    private fun beginWork() {
        activeWorkCount.incrementAndGet()
        lastLockRenewAt = SystemClock.elapsedRealtime()
        keepAlive()
    }

    private fun endWork() {
        if (activeWorkCount.decrementAndGet() < 0) activeWorkCount.set(0)
        keepAlive()
        serviceBusy = isBusyNow()
        if (deferredStop) ensureDeferredStopWatch()
    }

    private fun ensureDeferredStopWatch() {
        if (!deferredStop || deferredStopJob?.isActive == true) return
        deferredStopJob = serviceScope.launch {
            while (isActive && deferredStop) {
                delay(1_000L)
                maybeRunDeferredStop()
            }
        }
    }

    private fun maybeRunDeferredStop() {
        if (!deferredStop || isBusyNow()) return
        deferredStop = false
        deferredStopJob?.cancel()
        deferredStopJob = null
        serviceBusy = false
        if (TransferQueueRepository.serverRunning.value ||
            NearbyTransferManager.isAdvertising.value ||
            pcAllowedManually
        ) {
            updateNotification()
            return
        }
        stopServer(force = true)
    }

    private fun beginTransfer(transfer: ActiveTransfer) {
        synchronized(activeTransferLock) { activeTransfer = transfer }
        transfer.rate.reset()
        lastProgressNotify = 0L
        ReceiverNotifications.beginTransfer(
            ReceiverNotifications.Slot.SERVER,
            transfer.notificationKey
        )
        beginWork()
        updateNotification()
    }

    private fun reportTransferProgress(transfer: ActiveTransfer, bytes: Long) {
        if (transfer.cancelled) throw java.io.IOException("Transfer stopped")
        transfer.bytes = bytes
        val now = SystemClock.elapsedRealtime()
        if (now - lastLockRenewAt >= 60_000L) {
            lastLockRenewAt = now
            renewWakeLock()
        }
        val speed = transfer.rate.add(now, bytes)
        transfer.speedBps = speed
        transfer.etaSeconds = TransferFormat.etaSeconds(
            (transfer.totalBytes - bytes).coerceAtLeast(0L),
            speed
        ) ?: 0L
        val complete = transfer.totalBytes > 0L && bytes >= transfer.totalBytes
        if (activeTransfer === transfer && (now - lastProgressNotify >= 200L || complete)) {
            lastProgressNotify = now
            updateNotification()
        }
        val queueId = transfer.queueItemId
        if (queueId != null && (now - transfer.lastQueuePush >= 200L || complete)) {
            transfer.lastQueuePush = now
            TransferQueueRepository.markProgress(
                queueId,
                bytes,
                transfer.speedBps,
                transfer.etaSeconds
            )
        }
    }

    private fun finishTransfer(transfer: ActiveTransfer, success: Boolean) {
        // A retry, a finally block or a second callback must not finish twice or post
        // a second terminal notification for the same transfer.
        if (!transfer.finished.compareAndSet(false, true)) return
        val ok = success && !transfer.cancelled
        transfer.completed = ok
        transfer.failed = !ok
        transfer.rate.reset()
        if (ok && transfer.totalBytes > 0L) transfer.bytes = transfer.totalBytes
        if (ok) {
            transfer.speedBps = 0L
            transfer.etaSeconds = 0L
        }
        endWork()
        if (activeTransfer !== transfer) return
        ReceiverNotifications.postTerminalOnce(
            this,
            ReceiverNotifications.Slot.SERVER,
            transfer.notificationKey,
            "terminal:${transfer.notificationKey}:${if (ok) "ok" else "failed"}"
        ) { buildNotification() }
        serviceScope.launch {
            delay(3_000L)
            if (activeTransfer === transfer) {
                activeTransfer = null
                updateNotification()
            }
            if (deferredStop) ensureDeferredStopWatch()
        }
    }

    private fun cancelActiveTransfer() {
        val transfer = activeTransfer ?: return
        transfer.cancelled = true
        if (transfer.peerReceive) {
            NearbyTransferManager.finishLanReceive(false, "Transfer stopped.")
        }
        finishTransfer(transfer, false)
        if (!TransferQueueRepository.serverRunning.value &&
            !NearbyTransferManager.isAdvertising.value
        ) {
            deferredStop = true
            ensureDeferredStopWatch()
        }
    }

    /** Fails the live transfer and posts its terminal state before tearing down. */
    private fun failActiveTransfer(note: String) {
        val transfer = activeTransfer ?: return
        transfer.cancelled = true
        if (transfer.peerReceive) {
            NearbyTransferManager.finishLanReceive(false, note)
        }
        finishTransfer(transfer, false)
    }

    /** Called by stopIfUnused when work must finish before the server can stop. */
    fun deferStopIfUnused() {
        deferredStop = true
        ensureDeferredStopWatch()
    }

    /**
     * Turns receiving off from the notification action. The guard makes a double tap
     * harmless: the first tap stops receiving and the second tap is ignored.
     */
    private fun stopReceivingSafely() {
        if (!receivingStopGuard.compareAndSet(false, true)) return
        try {
            NearbyTransferManager.setVisible(this, false)
            if (TransferQueueRepository.serverRunning.value) {
                updateNotification()
            } else {
                stopServer()
            }
        } finally {
            serviceScope.launch {
                delay(500L)
                receivingStopGuard.set(false)
            }
        }
    }

    /**
     * Stops only the PC server. Phone-to-phone receiving keeps the HTTP server up
     * when it is on, so the two toggles stay independent.
     */
    private fun stopPcServer() {
        clearUsbTetherPrompt(this)
        pcAllowedManually = false
        TransferQueueRepository.setServerRunning(false)
        if (NearbyTransferManager.isAdvertising.value) {
            updateNotification()
        } else {
            stopServer()
        }
    }

    private fun stopServer(force: Boolean = false) {
        if (!force && isBusyNow()) {
            deferredStop = true
            serviceBusy = true
            Log.d(TAG, "Server stop deferred while a transfer or offer is active")
            ensureDeferredStopWatch()
            return
        }
        // Give a live transfer an explicit terminal state before the socket disappears.
        activeTransfer?.let { transfer ->
            transfer.cancelled = true
            if (transfer.peerReceive) {
                NearbyTransferManager.finishLanReceive(false, "Transfer stopped.")
            }
            finishTransfer(transfer, false)
        }
        deferredStop = false
        deferredStopJob?.cancel()
        deferredStopJob = null
        startInProgress = false
        serviceBusy = false
        pcAllowedManually = false
        try {
            stopServerAction?.invoke()
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping server", e)
        }
        stopServerAction = null
        try {
            tlsRelay?.stop()
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping the HTTPS relay", e)
        }
        tlsRelay = null
        sslContext = null
        certificateFingerprint = null
        VideoTransferCoordinator.cleanup(applicationContext)
        notificationJob?.cancel()
        notificationJob = null
        stopIdleWatch()
        stopObservingNetwork()
        stopPcLinkWatch()
        activeTransfer = null
        releaseLocks()
        LanInbox.noteServerStopped()
        ServerAuth.revokeEphemeral()
        ClipboardHandoff.clear()
        TransferQueueRepository.setServerRunning(false)
        stopForeground(true)
        stopSelf()
        Log.d(TAG, "Server stopped")
    }

    private fun Application.configureRoutes() {
        routing {
            // Zero-install web UI (the page itself asks for the PIN)
            get("/") {
                if (!pcBrowserAllowed()) {
                    call.respondText(pcBrowserClosedText(), status = HttpStatusCode.NotFound)
                    return@get
                }
                if (redirectHttpToHttps(call)) return@get
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respondText(indexHtml, ContentType.Text.Html)
            }

            get("/favicon.ico") {
                call.respond(HttpStatusCode.NoContent)
            }

            // An iPhone (or an Android browser) can add this page to the home screen:
            // these two files give it a name, a colour and an icon. The page is then an
            // app on the phone without an install and without an app store.
            get("/manifest.webmanifest") {
                call.response.header(HttpHeaders.CacheControl, "no-cache")
                call.respondText(
                    MANIFEST_JSON,
                    ContentType.parse("application/manifest+json")
                )
            }

            get("/apple-touch-icon.png") {
                call.response.header(HttpHeaders.CacheControl, "max-age=86400")
                call.respondBytes(iconPng, ContentType.Image.PNG)
            }

            // The PC installs this file once and then trusts the HTTPS link. It holds
            // only the public certificate, so no PIN is needed.
            get("/kineto.crt") {
                val certificate = keyStore?.getCertificate(CERT_ALIAS)
                    ?: if (ensureCertificate()) keyStore?.getCertificate(CERT_ALIAS) else null
                if (certificate == null) {
                    call.respondText(
                        "Turn on HTTPS for the PC link in Kineto Settings.",
                        status = HttpStatusCode.NotFound
                    )
                    return@get
                }
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.response.header(
                    HttpHeaders.ContentDisposition,
                    "attachment; filename=\"kineto.crt\""
                )
                call.respondBytes(
                    certificate.encoded,
                    ContentType.parse("application/x-x509-ca-cert")
                )
            }

            // Public certificate fingerprint for the runtime trust indicator.
            get("/api/cert") {
                if (!pcBrowserAllowed()) {
                    call.respond(HttpStatusCode.NotFound)
                    return@get
                }
                if (certificateFingerprint.isNullOrBlank()) ensureCertificate()
                val fingerprint = certificateFingerprint.orEmpty()
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respondText(
                    JSONObject()
                        .put("available", fingerprint.isNotBlank())
                        .put("fingerprint", fingerprint)
                        .put("https", isHttpsRequest(call))
                        .toString(),
                    ContentType.Application.Json
                )
            }

            // Session state for the browser gate: authenticated or not, plus the
            // pairing options the phone currently allows.
            get("/api/auth/status") {
                if (!pcBrowserAllowed()) {
                    call.respond(HttpStatusCode.NotFound)
                    return@get
                }
                if (requireHttpsForApi(call)) return@get
                val session = ServerAuth.validate(this@KinetoServerService, tokenOf(call))
                if (session != null) lastActivityMs = SystemClock.elapsedRealtime()
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respondText(
                    JSONObject()
                        .put("authenticated", session != null)
                        .put("mode", session?.mode ?: "")
                        .put("deviceName", deviceDisplayName(this@KinetoServerService))
                        .put("transport", transportLabelFor(call))
                        .put("incognito", AppPreferences.incognitoMode.value)
                        .put("fingerprint", certificateFingerprint.orEmpty())
                        .put("https", isHttpsRequest(call))
                        .put("expiresAt", session?.expiresAt ?: 0L)
                        .put(
                            "guestTtlMinutes",
                            AppPreferences.guestTtlMinutesFor(this@KinetoServerService)
                        )
                        .put(
                            "clipboardSync",
                            ClipboardHandoff.isEnabledForPc(this@KinetoServerService)
                        )
                        .put(
                            "clipboardSession",
                            session != null && session.clipboardSync &&
                                ClipboardHandoff.isEnabledForPc(this@KinetoServerService)
                        )
                        .toString(),
                    ContentType.Application.Json
                )
            }

            // Unlock: PIN (or an already approved device) becomes an HttpOnly session
            // cookie. Only this route checks the PIN. The old /api/auth/session path is
            // kept as an alias so older pages keep working.
            post("/api/auth/unlock") {
                handleUnlock(call)
            }

            post("/api/auth/session") {
                handleUnlock(call)
            }

            // Live state channel for the PC page. Server-Sent Events push a small tick
            // whenever files, clipboard or scratchpad change. The page reconnects with
            // exponential backoff and keeps only a slow safety poll.
            get("/api/events") {
                if (!pcBrowserAllowed()) {
                    call.respondText(pcBrowserClosedText(), status = HttpStatusCode.NotFound)
                    return@get
                }
                if (!authorize(call)) return@get
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.response.header("X-Accel-Buffering", "no")
                call.respondTextWriter(ContentType.Text.EventStream) {
                    var lastFiles = -1L
                    var lastClip = -1L
                    var lastScratch = -1L
                    var lastBeat = 0L
                    try {
                        while (TransferQueueRepository.serverRunning.value) {
                            val files = TransferQueueRepository.revision
                            val clip = ClipboardHandoff.state.value.version
                            val scratch = AppPreferences.scratchpad.value.version
                            if (files != lastFiles || clip != lastClip || scratch != lastScratch) {
                                lastFiles = files
                                lastClip = clip
                                lastScratch = scratch
                                write("event: sync\n")
                                write(
                                    "data: {\"files\":$files,\"clipboard\":$clip," +
                                        "\"scratchpad\":$scratch}\n\n"
                                )
                                flush()
                            }
                            val now = SystemClock.elapsedRealtime()
                            if (now - lastBeat >= 15_000L) {
                                write(": keep-alive\n\n")
                                flush()
                                lastBeat = now
                            }
                            delay(300L)
                        }
                    } catch (e: Exception) {
                        Log.d(TAG, "Live stream closed: ${e.message}")
                    }
                }
            }

            // List queued files as JSON. Cheap polling: the browser sends back the ETag.
            get("/api/files") {
                if (!pcBrowserAllowed()) {
                    call.respondText(pcBrowserClosedText(), status = HttpStatusCode.NotFound)
                    return@get
                }
                if (!authorize(call)) return@get

                val etag = "W/\"${TransferQueueRepository.revision}\""
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.response.header(HttpHeaders.ETag, etag)

                if (call.request.headers[HttpHeaders.IfNoneMatch] == etag) {
                    call.respond(HttpStatusCode.NotModified)
                    return@get
                }

                // The PC page only sees files shared from the PC side; phone-to-phone
                // transfers and phone picks live on the Phone tab, never here.
                val pcFiles = TransferQueueRepository.queue.value.filter {
                    (it.source == QueuedItem.SOURCE_PC || (it.shared && !it.pcSent && !it.phoneSent)) &&
                        it.status != QueuedItem.STATUS_RECEIVED
                }
                call.respondText(
                    jsonFor(pcFiles),
                    ContentType.Application.Json
                )
            }

            // Cross-device "Continue watching" positions. One small JSON record per
            // video, keyed by lower-cased name + byte size, so the PC browser and the
            // phone player find the same entry without touching active streams.
            fun playbackKeyFor(
                explicitKey: String,
                name: String,
                sizeBytes: Long,
                item: QueuedItem?
            ): String {
                if (item != null) return PlaybackStore.keyFor(item.fileName, item.sizeBytes)
                if (explicitKey.isNotBlank()) return explicitKey.trim().take(300)
                if (name.isNotBlank()) return PlaybackStore.keyFor(name, sizeBytes)
                return ""
            }

            get("/api/playback") {
                if (!pcBrowserAllowed()) {
                    call.respondText(pcBrowserClosedText(), status = HttpStatusCode.NotFound)
                    return@get
                }
                if (!authorize(call)) return@get
                val id = call.request.queryParameters["id"].orEmpty()
                val item = if (id.isNotBlank()) {
                    TransferQueueRepository.queue.value.firstOrNull { it.id == id }
                } else {
                    null
                }
                val key = playbackKeyFor(
                    call.request.queryParameters["key"].orEmpty(),
                    call.request.queryParameters["name"].orEmpty(),
                    call.request.queryParameters["sizeBytes"]?.toLongOrNull() ?: 0L,
                    item
                )
                if (key.isBlank()) {
                    call.response.header(HttpHeaders.CacheControl, "no-store")
                    call.respondText(
                        JSONObject().put("hasPosition", false).toString(),
                        status = HttpStatusCode.BadRequest,
                        contentType = ContentType.Application.Json
                    )
                    return@get
                }
                val saved = withContext(Dispatchers.IO) {
                    PlaybackStore.get(applicationContext, key)
                }
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respondText(
                    JSONObject()
                        .put("key", key)
                        .put("hasPosition", saved != null)
                        .put("positionMs", saved?.positionMs ?: 0L)
                        .put("durationMs", saved?.durationMs ?: 0L)
                        .put("updatedAt", saved?.updatedAt ?: 0L)
                        .toString(),
                    ContentType.Application.Json
                )
            }

            post("/api/playback") {
                if (!pcBrowserAllowed()) {
                    call.respondText(pcBrowserClosedText(), status = HttpStatusCode.NotFound)
                    return@post
                }
                if (!authorize(call)) return@post
                val declared = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                if (declared != null && declared > 4096L) {
                    call.respondText(
                        "That playback update is too large.",
                        status = HttpStatusCode.PayloadTooLarge
                    )
                    return@post
                }
                val capped = call.readBodyCapped(4096L)
                if (capped.tooLarge) {
                    call.respondText(
                        "That playback update is too large.",
                        status = HttpStatusCode.PayloadTooLarge
                    )
                    return@post
                }
                val json = runCatching { JSONObject(capped.text ?: "") }.getOrNull()
                if (json == null) {
                    call.respondText(
                        "Send a JSON playback position.",
                        status = HttpStatusCode.BadRequest
                    )
                    return@post
                }
                val id = json.optString("id")
                val item = if (id.isNotBlank()) {
                    TransferQueueRepository.queue.value.firstOrNull { it.id == id }
                } else {
                    null
                }
                val key = playbackKeyFor(
                    json.optString("key"),
                    json.optString("name"),
                    json.optLong("sizeBytes", 0L),
                    item
                )
                if (key.isBlank()) {
                    call.respondText(
                        "Missing the video key.",
                        status = HttpStatusCode.BadRequest
                    )
                    return@post
                }
                val positionMs = json.optLong("positionMs", 0L).coerceAtLeast(0L)
                val durationMs = json.optLong("durationMs", 0L).coerceAtLeast(0L)
                val saved = withContext(Dispatchers.IO) {
                    PlaybackStore.save(applicationContext, key, positionMs, durationMs)
                }
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respondText(
                    JSONObject()
                        .put("key", key)
                        .put("hasPosition", saved != null)
                        .put("positionMs", saved?.positionMs ?: 0L)
                        .put("durationMs", saved?.durationMs ?: 0L)
                        .put("updatedAt", saved?.updatedAt ?: 0L)
                        .toString(),
                    ContentType.Application.Json
                )
            }

            // Last-48-hour transfer history in both directions, with live availability.
            get("/api/history") {
                if (!pcBrowserAllowed()) {
                    call.respondText(pcBrowserClosedText(), status = HttpStatusCode.NotFound)
                    return@get
                }
                if (!authorize(call)) return@get
                val array = org.json.JSONArray()
                HistoryStore.entries.value.forEach { entry ->
                    array.put(
                        JSONObject()
                            .put("id", entry.id)
                            .put("name", entry.name)
                            .put("mimeType", entry.mimeType)
                            .put("sizeBytes", entry.sizeBytes)
                            .put("direction", entry.direction)
                            .put("transport", entry.transport)
                            .put("at", entry.at)
                            .put("status", entry.status)
                            .put("available", HistoryStore.isAvailable(this@KinetoServerService, entry))
                    )
                }
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respondText(
                    JSONObject().put("items", array).toString(),
                    ContentType.Application.Json
                )
            }

            post("/api/history/remove") {
                if (!pcBrowserAllowed()) {
                    call.respondText(pcBrowserClosedText(), status = HttpStatusCode.NotFound)
                    return@post
                }
                if (!authorize(call)) return@post
                val capped = call.readBodyCapped(4096L)
                if (capped.tooLarge) {
                    call.respondText("That request is too large.", status = HttpStatusCode.PayloadTooLarge)
                    return@post
                }
                val id = runCatching { JSONObject(capped.text ?: "").optString("id") }
                    .getOrNull().orEmpty()
                if (id.isBlank()) {
                    call.respondText("Missing entry id.", status = HttpStatusCode.BadRequest)
                    return@post
                }
                HistoryStore.remove(this@KinetoServerService, id)
                call.respondText("Removed", ContentType.Text.Plain)
            }

            post("/api/history/resend") {
                if (!pcBrowserAllowed()) {
                    call.respondText(pcBrowserClosedText(), status = HttpStatusCode.NotFound)
                    return@post
                }
                if (!authorize(call)) return@post
                val capped = call.readBodyCapped(4096L)
                if (capped.tooLarge) {
                    call.respondText("That request is too large.", status = HttpStatusCode.PayloadTooLarge)
                    return@post
                }
                val id = runCatching { JSONObject(capped.text ?: "").optString("id") }
                    .getOrNull().orEmpty()
                val entry = HistoryStore.find(id)
                if (entry == null) {
                    call.respondText("Not in history.", status = HttpStatusCode.NotFound)
                    return@post
                }
                if (!HistoryStore.isAvailable(this@KinetoServerService, entry)) {
                    call.respondText(
                        "The file is no longer on the phone.",
                        status = HttpStatusCode.NotFound
                    )
                    return@post
                }
                val item = QueuedItem(
                    fileName = entry.name,
                    mimeType = entry.mimeType,
                    sizeBytes = entry.sizeBytes,
                    contentUri = Uri.parse(entry.uri),
                    status = QueuedItem.STATUS_SENT,
                    bytesTransferred = entry.sizeBytes,
                    source = QueuedItem.SOURCE_PC
                )
                TransferQueueRepository.enqueue(item)
                call.respondText("Added back to files", ContentType.Text.Plain)
            }

            get("/api/history/hash") {
                if (!pcBrowserAllowed()) {
                    call.respondText(pcBrowserClosedText(), status = HttpStatusCode.NotFound)
                    return@get
                }
                if (!authorize(call)) return@get
                val id = call.request.queryParameters["id"].orEmpty()
                val entry = HistoryStore.find(id)
                if (entry == null) {
                    call.respondText("Not in history.", status = HttpStatusCode.NotFound)
                    return@get
                }
                val hash = kotlinx.coroutines.withContext(Dispatchers.IO) {
                    HistoryStore.sha256(this@KinetoServerService, entry)
                }
                if (hash.isBlank()) {
                    call.respondText(
                        "The file is no longer on the phone.",
                        status = HttpStatusCode.NotFound
                    )
                    return@get
                }
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respondText(
                    JSONObject().put("hash", hash).toString(),
                    ContentType.Application.Json
                )
            }

            get("/api/history/download/{id}") {
                if (!pcBrowserAllowed()) {
                    call.respondText(pcBrowserClosedText(), status = HttpStatusCode.NotFound)
                    return@get
                }
                if (!authorize(call)) return@get
                val id = call.parameters["id"].orEmpty()
                val entry = HistoryStore.find(id)
                if (entry == null) {
                    call.respondText("Not in history.", status = HttpStatusCode.NotFound)
                    return@get
                }
                val historyUri = runCatching { Uri.parse(entry.uri) }.getOrNull()
                val stream: InputStream? = try {
                    if (historyUri?.scheme == "file") {
                        File(historyUri.path ?: "").inputStream()
                    } else if (historyUri != null) {
                        contentResolver.openInputStream(historyUri)
                    } else {
                        null
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Could not open history file ${entry.name}", e)
                    null
                }
                if (stream == null) {
                    call.respondText(
                        "The file is no longer on the phone.",
                        status = HttpStatusCode.NotFound
                    )
                    return@get
                }
                val safeName = headerSafeName(entry.name)
                val encodedName = URLEncoder.encode(entry.name, "UTF-8").replace("+", "%20")
                call.response.header(
                    HttpHeaders.ContentDisposition,
                    "attachment; filename=\"$safeName\"; filename*=UTF-8''$encodedName"
                )
                call.response.header(HttpHeaders.CacheControl, "no-store")
                val declaredType = entry.mimeType
                    .takeIf { it.isNotBlank() && it != "*/*" && !it.endsWith("/*") }
                    ?: "application/octet-stream"
                val contentType = try {
                    ContentType.parse(declaredType)
                } catch (e: Exception) {
                    ContentType.Application.OctetStream
                }
                try {
                    call.respondOutputStream(
                        contentType = contentType,
                        status = HttpStatusCode.OK,
                        contentLength = entry.sizeBytes.takeIf { it > 0L }
                    ) {
                        stream.use { input ->
                            val buffer = ByteArray(BUFFER_SIZE)
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                write(buffer, 0, read)
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.d(TAG, "History download of ${entry.name} ended: ${e.message}")
                }
            }

            // The shared clipboard, in both directions. It needs the same PIN as the
            // file routes and never touches the disk.
            fun clipboardJson(): String {
                val state = ClipboardHandoff.state.value
                val link = ClipboardHandoff.normalizeLink(state.text)
                return JSONObject()
                    .put("text", state.text)
                    .put("source", state.source.name)
                    .put("updatedAt", state.updatedAtMillis)
                    .put("version", state.version)
                    .put("kind", ClipboardHandoff.kindOf(state.text).name)
                    .put("url", link ?: "")
                    .put("downloadable", link != null && ClipboardHandoff.isDownloadableLink(link))
                    .toString()
            }

            get("/api/clipboard") {
                if (!pcBrowserAllowed()) {
                    call.respond(HttpStatusCode.NotFound)
                    return@get
                }
                if (!authorize(call)) return@get
                if (!clipboardAllowed(call)) return@get

                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respondText(clipboardJson(), ContentType.Application.Json)
            }

            // Text typed on the PC: store it and write it to the phone clipboard now,
            // so the user can paste it in any app without opening Kineto.
            post("/api/clipboard") {
                if (!pcBrowserAllowed()) {
                    call.respond(HttpStatusCode.NotFound)
                    return@post
                }
                if (!authorize(call)) return@post
                if (!clipboardAllowed(call)) return@post

                val declared = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                if (declared != null && declared > ClipboardHandoff.MAX_CHARS) {
                    call.respondText(
                        "That text is too long.",
                        status = HttpStatusCode.PayloadTooLarge
                    )
                    return@post
                }

                val capped = call.readBodyCapped(ClipboardHandoff.MAX_CHARS.toLong())
                if (capped.tooLarge) {
                    call.respondText(
                        "That text is too long.",
                        status = HttpStatusCode.PayloadTooLarge
                    )
                    return@post
                }
                val body = capped.text ?: ""
                if (body.length > ClipboardHandoff.MAX_CHARS) {
                    call.respondText(
                        "That text is too long.",
                        status = HttpStatusCode.PayloadTooLarge
                    )
                    return@post
                }
                val text = runCatching { JSONObject(body).optString("text") }
                    .getOrNull()
                    .orEmpty()
                if (text.isBlank()) {
                    call.respondText(
                        "There is no text to send.",
                        status = HttpStatusCode.BadRequest
                    )
                    return@post
                }

                ClipboardHandoff.updateFromPc(text, applicationContext)
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respondText(clipboardJson(), ContentType.Application.Json)
            }

            post("/api/clipboard/clear") {
                if (!pcBrowserAllowed()) {
                    call.respond(HttpStatusCode.NotFound)
                    return@post
                }
                if (!authorize(call)) return@post
                if (!clipboardAllowed(call)) return@post

                ClipboardHandoff.clear()
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respond(HttpStatusCode.NoContent)
            }

            // Live text/link scratchpad shared by the phone app and the PC page. It is
            // persisted only while Incognito mode is off (see AppPreferences).
            fun scratchpadJson(): String {
                val state = AppPreferences.scratchpad.value
                return JSONObject()
                    .put("text", state.text)
                    .put("source", state.source)
                    .put("updatedAt", state.updatedAtMillis)
                    .put("version", state.version)
                    .put(
                        "incognito",
                        AppPreferences.isIncognito(this@KinetoServerService)
                    )
                    .toString()
            }

            get("/api/scratchpad") {
                if (!pcBrowserAllowed()) {
                    call.respond(HttpStatusCode.NotFound)
                    return@get
                }
                if (!authorize(call)) return@get
                AppPreferences.ensureLoaded(this@KinetoServerService)
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respondText(scratchpadJson(), ContentType.Application.Json)
            }

            post("/api/scratchpad") {
                if (!pcBrowserAllowed()) {
                    call.respond(HttpStatusCode.NotFound)
                    return@post
                }
                if (!authorize(call)) return@post
                AppPreferences.ensureLoaded(this@KinetoServerService)

                val maxChars = AppPreferences.MAX_SCRATCHPAD_CHARS
                val declared = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                if (declared != null && declared > maxChars * 6L + 4096L) {
                    call.respondText(
                        "That scratchpad note is too long.",
                        status = HttpStatusCode.PayloadTooLarge
                    )
                    return@post
                }
                val capped = call.readBodyCapped(maxChars * 6L + 4096L)
                if (capped.tooLarge) {
                    call.respondText(
                        "That scratchpad note is too long.",
                        status = HttpStatusCode.PayloadTooLarge
                    )
                    return@post
                }
                val body = capped.text ?: ""
                if (body.length > maxChars * 6 + 4096) {
                    call.respondText(
                        "That scratchpad note is too long.",
                        status = HttpStatusCode.PayloadTooLarge
                    )
                    return@post
                }
                val json = runCatching { JSONObject(body) }.getOrNull()
                if (json == null) {
                    call.respondText(
                        "Send a JSON object with text or clear.",
                        status = HttpStatusCode.BadRequest
                    )
                    return@post
                }
                val clear = json.optBoolean("clear", false)
                val text = json.optString("text")
                if (!clear && text.length > maxChars) {
                    call.respondText(
                        "That scratchpad note is too long.",
                        status = HttpStatusCode.PayloadTooLarge
                    )
                    return@post
                }

                if (clear || text.isEmpty()) {
                    AppPreferences.clearScratchpad(this@KinetoServerService)
                } else {
                    AppPreferences.updateScratchpad(
                        this@KinetoServerService,
                        text,
                        AppPreferences.SCRATCHPAD_SOURCE_PC
                    )
                }
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respondText(scratchpadJson(), ContentType.Application.Json)
            }

            // The web UI validates a download before handing it to the browser, so a
            // missing/unreadable file is reported as an error instead of being saved as
            // an error page. HEAD never transfers the file contents.
            head("/api/download/{id}") {
                if (!pcBrowserAllowed()) {
                    call.respond(HttpStatusCode.NotFound)
                    return@head
                }
                if (!authorize(call)) return@head

                val id = call.parameters["id"]
                val item = TransferQueueRepository.queue.value.firstOrNull {
                    it.id == id && (it.source == QueuedItem.SOURCE_PC || it.shared)
                }
                if (item == null) {
                    call.respond(HttpStatusCode.NotFound)
                    return@head
                }
                val readable = try {
                    contentResolver.openInputStream(item.contentUri)?.use { true } ?: false
                } catch (e: Exception) {
                    Log.w(TAG, "Could not open ${item.contentUri}", e)
                    false
                }
                if (!readable) {
                    call.respond(HttpStatusCode.NotFound)
                    return@head
                }
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respond(HttpStatusCode.OK)
            }

            // Live playback for the PC browser. Byte ranges let the video start at
            // once and let the timeline jump without downloading the whole file.
            get("/api/stream") {
                if (!pcBrowserAllowed()) {
                    call.respondText(pcBrowserClosedText(), status = HttpStatusCode.NotFound)
                    return@get
                }
                if (!authorize(call)) return@get

                val id = call.request.queryParameters["id"]
                val item = TransferQueueRepository.queue.value.firstOrNull {
                    it.id == id && (it.source == QueuedItem.SOURCE_PC || it.shared)
                }
                if (item == null) {
                    call.respondText(
                        "This file is no longer in the queue.",
                        status = HttpStatusCode.NotFound
                    )
                    return@get
                }

                val totalSize = fileSize(item.contentUri, item.sizeBytes)
                if (totalSize <= 0L) {
                    call.respondText(
                        "The phone cannot read this file any more. Share it again.",
                        status = HttpStatusCode.NotFound
                    )
                    return@get
                }

                val safeName = headerSafeName(item.fileName)
                val encodedName = URLEncoder.encode(item.fileName, "UTF-8").replace("+", "%20")
                call.response.header(HttpHeaders.AcceptRanges, "bytes")
                call.response.header(HttpHeaders.CacheControl, "no-store")
                // "inline" makes the browser play the file instead of saving it.
                call.response.header(
                    HttpHeaders.ContentDisposition,
                    "inline; filename=\"$safeName\"; filename*=UTF-8''$encodedName"
                )

                val rangeHeader = call.request.headers[HttpHeaders.Range]
                val range = ByteRange.parse(rangeHeader, totalSize)
                if (range == null && !rangeHeader.isNullOrBlank()) {
                    call.response.header(HttpHeaders.ContentRange, "bytes */$totalSize")
                    call.respondText(
                        "That byte range is not in this file.",
                        status = HttpStatusCode.RequestedRangeNotSatisfiable
                    )
                    return@get
                }

                val start = range?.first ?: 0L
                val end = range?.second ?: (totalSize - 1L)
                val chunkLength = end - start + 1L
                if (range != null) {
                    call.response.header(
                        HttpHeaders.ContentRange,
                        "bytes $start-$end/$totalSize"
                    )
                }

                val stream: InputStream? = try {
                    contentResolver.openInputStream(item.contentUri)
                } catch (e: Exception) {
                    Log.w(TAG, "Could not open ${item.contentUri}", e)
                    null
                }
                if (stream == null) {
                    call.respondText(
                        "The phone cannot read this file any more. Share it again.",
                        status = HttpStatusCode.NotFound
                    )
                    return@get
                }

                // A long video can outlast the lock timeout, so renew it here.
                beginWork()

                val contentType = try {
                    ContentType.parse(streamMimeType(item))
                } catch (e: Exception) {
                    ContentType.Application.OctetStream
                }

                try {
                    call.respondOutputStream(
                        contentType = contentType,
                        status = if (range == null) {
                            HttpStatusCode.OK
                        } else {
                            HttpStatusCode.PartialContent
                        },
                        contentLength = chunkLength
                    ) {
                        stream.use { input ->
                            skipFully(input, start)
                            val buffer = ByteArray(STREAM_BUFFER_SIZE)
                            var remaining = chunkLength
                            while (remaining > 0L) {
                                val want = minOf(remaining, buffer.size.toLong()).toInt()
                                val read = input.read(buffer, 0, want)
                                if (read < 0) break
                                write(buffer, 0, read)
                                remaining -= read
                            }
                        }
                    }
                } catch (e: Exception) {
                    // The browser closed the player or jumped to a new position. The
                    // connection is gone, so this is normal and must not stop the server.
                    Log.d(TAG, "Playback of ${item.fileName} ended: ${e.message}")
                } finally {
                    endWork()
                }
            }

            // Stream one file by ID.
            get("/api/download/{id}") {
                if (!pcBrowserAllowed()) {
                    call.respondText(pcBrowserClosedText(), status = HttpStatusCode.NotFound)
                    return@get
                }
                if (!authorize(call)) return@get

                val id = call.parameters["id"]
                val item = TransferQueueRepository.queue.value.firstOrNull {
                    it.id == id && (it.source == QueuedItem.SOURCE_PC || it.shared)
                }
                if (item == null) {
                    call.respondText(
                        "This file is no longer in the queue.",
                        status = HttpStatusCode.NotFound
                    )
                    return@get
                }

                val stream: InputStream? = try {
                    contentResolver.openInputStream(item.contentUri)
                } catch (e: Exception) {
                    Log.w(TAG, "Could not open ${item.contentUri}", e)
                    null
                }
                if (stream == null) {
                    call.respondText(
                        "The phone cannot read this file any more. Share it again.",
                        status = HttpStatusCode.NotFound
                    )
                    return@get
                }

                val safeName = headerSafeName(item.fileName)
                val encodedName = URLEncoder.encode(item.fileName, "UTF-8").replace("+", "%20")
                call.response.header(
                    HttpHeaders.ContentDisposition,
                    "attachment; filename=\"$safeName\"; filename*=UTF-8''$encodedName"
                )
                call.response.header(HttpHeaders.CacheControl, "no-store")

                // Never emit a wildcard content type such as "*/*"; browsers do not
                // know what to do with it and the saved file loses its type.
                val declaredType = item.mimeType
                    .takeIf { it.isNotBlank() && it != "*/*" && !it.endsWith("/*") }
                    ?: "application/octet-stream"
                val contentType = try {
                    ContentType.parse(declaredType)
                } catch (e: Exception) {
                    ContentType.Application.OctetStream
                }

                val sharedItem = item.shared
                TransferQueueRepository.markStatus(item.id, QueuedItem.STATUS_DOWNLOADING)
                renewWakeLock()
                val transfer = ActiveTransfer(
                    name = item.fileName,
                    outgoing = true,
                    totalBytes = item.sizeBytes,
                    queueItemId = item.id,
                    notificationKey = "download:${item.id}:${transferSeq.incrementAndGet()}"
                )
                beginTransfer(transfer)
                var completed = false
                try {
                    call.respondOutputStream(
                        contentType = contentType,
                        status = HttpStatusCode.OK,
                        contentLength = item.sizeBytes.takeIf { it > 0 }
                    ) {
                        stream.use { input ->
                            val buffer = ByteArray(BUFFER_SIZE)
                            var sent = 0L
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                write(buffer, 0, read)
                                sent += read
                                reportTransferProgress(transfer, sent)
                            }
                        }
                    }
                    completed = true
                } catch (e: Exception) {
                    if (transfer.cancelled) {
                        Log.d(TAG, "Download of ${item.fileName} stopped by user")
                    } else {
                        Log.e(TAG, "Failed to stream ${item.fileName}", e)
                    }
                }
                finishTransfer(transfer, completed)

                if (completed) {
                    if (sharedItem) {
                        // Shared items stay visible in the Phone tab with a badge.
                        TransferQueueRepository.markPcSent(item.id)
                    } else if (AppPreferences.keepAfterDownload(this@KinetoServerService)) {
                        TransferQueueRepository.markStatus(item.id, QueuedItem.STATUS_SENT)
                    } else {
                        TransferQueueRepository.remove(item.id)
                    }
                    Log.d(TAG, "Sent ${item.fileName} (${item.sizeBytes} bytes)")
                } else {
                    // Let the phone retry the same file.
                    TransferQueueRepository.markProgress(item.id, 0L, 0L, 0L)
                    TransferQueueRepository.markStatus(item.id, QueuedItem.STATUS_QUEUED)
                }
            }

            // The PC asks the phone how to handle an incoming video: Download or Play.
            post("/api/upload/ask") {
                if (!pcBrowserAllowed()) {
                    call.respondText(pcBrowserClosedText(), status = HttpStatusCode.NotFound)
                    return@post
                }
                if (!authorize(call)) return@post
                val capped = call.readBodyCapped(4096L)
                if (capped.tooLarge) {
                    call.respondText("That request is too large.", status = HttpStatusCode.PayloadTooLarge)
                    return@post
                }
                val body = runCatching { JSONObject(capped.text ?: "") }.getOrNull()
                val rawName = body?.optString("name").orEmpty()
                if (rawName.isBlank() || rawName.length > 255 ||
                    !LanInbox.isSafeIncomingName(rawName)
                ) {
                    call.respondText(
                        "That file name is not allowed.",
                        status = HttpStatusCode.BadRequest
                    )
                    return@post
                }
                val size = body?.optLong("size", 0L)?.coerceAtLeast(0L) ?: 0L
                if (size > MAX_UPLOAD_BYTES) {
                    call.respondText(
                        "That file is too large.",
                        status = HttpStatusCode.PayloadTooLarge
                    )
                    return@post
                }
                val mime = body?.optString("mime").orEmpty()
                    .ifBlank { guessMimeType(sanitizeFileName(rawName)) }
                keepAlive(POST_OFFER_GRACE_MS)
                val promptId = VideoTransferCoordinator.ask(
                    sanitizeFileName(rawName),
                    size,
                    mime
                )
                call.respondText(
                    JSONObject().put("id", promptId).put("state", "pending").toString(),
                    ContentType.Application.Json
                )
            }

            get("/api/upload/ask/{id}") {
                if (!pcBrowserAllowed()) {
                    call.respondText(pcBrowserClosedText(), status = HttpStatusCode.NotFound)
                    return@get
                }
                if (!authorize(call)) return@get
                val id = call.parameters["id"].orEmpty()
                val state = VideoTransferCoordinator.stateOf(id)
                if (state == null) {
                    call.respondText(
                        JSONObject().put("state", "unknown").toString(),
                        status = HttpStatusCode.NotFound,
                        contentType = ContentType.Application.Json
                    )
                    return@get
                }
                call.respondText(
                    JSONObject().put("state", state).toString(),
                    ContentType.Application.Json
                )
            }

            // Stream a video to the phone player with no file saved in Downloads.
            post("/api/upload/stream") {
                if (!pcBrowserAllowed()) {
                    call.respondText(pcBrowserClosedText(), status = HttpStatusCode.NotFound)
                    return@post
                }
                if (!authorize(call)) return@post
                val rawName = call.request.queryParameters["name"]
                    ?: call.request.headers["X-File-Name"]
                    ?: "upload"
                if (rawName.length > 255 || !LanInbox.isSafeIncomingName(rawName)) {
                    call.respondText(
                        "That file name is not allowed.",
                        status = HttpStatusCode.BadRequest
                    )
                    return@post
                }
                val declaredBytes = call.request.headers[HttpHeaders.ContentLength]
                    ?.toLongOrNull()
                    ?.takeIf { it > 0L }
                    ?: 0L
                val expectedBytes = declaredBytes.takeIf { it > 0L }
                    ?: call.request.headers["X-Kineto-Expected-Size"]
                        ?.toLongOrNull()
                        ?.takeIf { it > 0L }
                    ?: 0L
                if (expectedBytes > MAX_UPLOAD_BYTES) {
                    call.respondText(
                        "That file is too large.",
                        status = HttpStatusCode.PayloadTooLarge
                    )
                    return@post
                }
                if (expectedBytes > 0L) {
                    val freeBytes = runCatching {
                        StatFs(cacheDir.absolutePath).availableBytes
                    }.getOrDefault(Long.MAX_VALUE)
                    if (expectedBytes + MIN_FREE_AFTER_UPLOAD_BYTES > freeBytes) {
                        call.respondText(
                            "Not enough free space on the phone.",
                            status = HttpStatusCode.InsufficientStorage
                        )
                        return@post
                    }
                }
                val promptId = call.request.queryParameters["prompt"]
                if (!promptId.isNullOrBlank()) {
                    val state = VideoTransferCoordinator.stateOf(promptId)
                    if (state != null && state != "stream") {
                        call.respondText(
                            "The phone did not choose Play without downloading.",
                            status = HttpStatusCode.Conflict
                        )
                        return@post
                    }
                }
                call.receiveVideoUpload(rawName, expectedBytes, streamMode = true)
            }

            // Save one file uploaded from the PC into Downloads/Kineto.
            post("/api/upload") {
                if (!pcBrowserAllowed()) {
                    call.respondText(pcBrowserClosedText(), status = HttpStatusCode.NotFound)
                    return@post
                }
                if (!authorize(call)) return@post

                val rawName = call.request.queryParameters["name"]
                    ?: call.request.headers["X-File-Name"]
                    ?: "upload"
                if (rawName.length > 255 || !LanInbox.isSafeIncomingName(rawName)) {
                    call.respondText(
                        "That file name is not allowed.",
                        status = HttpStatusCode.BadRequest
                    )
                    return@post
                }
                val declaredBytes = call.request.headers[HttpHeaders.ContentLength]
                    ?.toLongOrNull()
                    ?.takeIf { it > 0L }
                    ?: 0L
                val expectedBytes = declaredBytes.takeIf { it > 0L }
                    ?: call.request.headers["X-Kineto-Expected-Size"]
                        ?.toLongOrNull()
                        ?.takeIf { it > 0L }
                    ?: 0L
                if (expectedBytes > MAX_UPLOAD_BYTES) {
                    call.respondText(
                        "That file is too large.",
                        status = HttpStatusCode.PayloadTooLarge
                    )
                    return@post
                }
                if (expectedBytes > 0L) {
                    val freeBytes = runCatching {
                        StatFs(filesDir.absolutePath).availableBytes
                    }.getOrDefault(Long.MAX_VALUE)
                    if (expectedBytes + MIN_FREE_AFTER_UPLOAD_BYTES > freeBytes) {
                        call.respondText(
                            "Not enough free space on the phone.",
                            status = HttpStatusCode.InsufficientStorage
                        )
                        return@post
                    }
                }
                val promptId = call.request.queryParameters["prompt"]
                if (!promptId.isNullOrBlank()) {
                    when (VideoTransferCoordinator.stateOf(promptId)) {
                        "download" -> {
                            call.receiveVideoUpload(rawName, expectedBytes, streamMode = false)
                            return@post
                        }
                        "stream" -> {
                            call.respondText(
                                "The phone chose Play without downloading.",
                                status = HttpStatusCode.Conflict
                            )
                            return@post
                        }
                    }
                }
                renewWakeLock()
                val uploadName = sanitizeFileName(rawName)
                val transfer = ActiveTransfer(
                    name = uploadName,
                    outgoing = false,
                    totalBytes = expectedBytes,
                    notificationKey = "upload:${transferSeq.incrementAndGet()}:$uploadName"
                )
                beginTransfer(transfer)
                val saved = try {
                    val channel = call.receiveChannel()
                    saveUpload(rawName, expectedSize = expectedBytes) {
                        ProgressInputStream(
                            channel.toInputStream(),
                            expectedSize = expectedBytes,
                            maxBytes = MAX_UPLOAD_BYTES
                        ) { bytes ->
                            reportTransferProgress(transfer, bytes)
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Upload failed", e)
                    null
                }
                finishTransfer(transfer, saved != null)

                if (saved == null) {
                    call.respondText(
                        "Could not save the file on the phone.",
                        status = HttpStatusCode.InternalServerError
                    )
                } else {
                    // Files uploaded from the PC belong to the PC section, so the
                    // native PC list can show and open what the PC just shared.
                    val uploaded = QueuedItem(
                        fileName = saved.name,
                        mimeType = guessMimeType(saved.name),
                        sizeBytes = saved.sizeBytes,
                        contentUri = saved.uri,
                        status = QueuedItem.STATUS_RECEIVED,
                        bytesTransferred = saved.sizeBytes,
                        source = QueuedItem.SOURCE_PC
                    )
                    TransferQueueRepository.enqueue(uploaded)
                    HistoryStore.record(
                        this@KinetoServerService,
                        uploaded,
                        QueuedItem.STATUS_RECEIVED,
                        HistoryStore.DIR_RECEIVED,
                        "Browser"
                    )
                    call.respondText(
                        JSONObject().put("saved", saved.name).toString(),
                        ContentType.Application.Json
                    )
                }
            }

            // ------------------------------------------------ Wi-Fi phone-to-phone

            // Step 1: the sending phone asks. The user answers here (or "Always accept").
            post("/api/peer/offer") {
                val capped = call.readBodyCapped(4096L)
                if (capped.tooLarge) {
                    call.respondText("That request is too large.", status = HttpStatusCode.PayloadTooLarge)
                    return@post
                }
                val body = runCatching { JSONObject(capped.text ?: "") }.getOrNull()
                val deviceName = body?.optString("deviceName").orEmpty()
                    .ifBlank { "Nearby phone" }
                    .take(40)
                val count = body?.optInt("fileCount", 1)?.coerceIn(1, 500) ?: 1
                val total = body?.optLong("totalBytes", 0L) ?: 0L
                // Persistent id of the sending phone; missing on older builds.
                val senderId = body?.optString("instanceId").orEmpty().trim().take(128)
                val nonce = body?.optString("nonce").orEmpty().trim().take(128)
                // A tap offer is allowed to wake receiving for this one session even when
                // the receiver had not tapped Receive yet. Without a valid tap nonce an
                // off receiver keeps rejecting offers exactly as before.
                val acceptedByNonce = NearbyTransferManager.consumeTapTrust(nonce)
                if (!NearbyTransferManager.isAdvertising.value) {
                    if (!acceptedByNonce) {
                        call.respondText(
                            "Receiving is off on this phone.",
                            status = HttpStatusCode.Conflict
                        )
                        return@post
                    }
                    NearbyTransferManager.autoEnableTapReceive(this@KinetoServerService)
                }
                val id = UUID.randomUUID().toString()
                val requestedSession = body?.optString("sessionId").orEmpty()
                    .ifBlank { body?.optString("correlationId").orEmpty() }
                    .trim()
                    .take(128)
                // Sender-generated session id shared by both phones and notifications.
                val correlationId = requestedSession.ifBlank { id }
                LanInbox.clearStale()
                LanInbox.registerOffer(id, correlationId, count, total, deviceName)
                // Auto-accept when the sender presents the one-time nonce from this
                // phone's NFC/QR handshake, or when the user already tapped "Always trust"
                // for this phone's persistent instanceId. Unknown phones still prompt.
                val acceptedByTrust = !acceptedByNonce && senderId.isNotEmpty() &&
                    AppPreferences.isTrustedDevice(
                        this@KinetoServerService,
                        senderId,
                        LanInbox.KIND_PHONE
                    )
                val accepted = acceptedByNonce || acceptedByTrust
                if (accepted) {
                    LanInbox.decide(id, true)
                    NearbyTransferManager.beginLanReceive(
                        deviceName = deviceName,
                        fileCount = count,
                        totalBytes = total,
                        correlationId = correlationId
                    )
                } else {
                    LanInbox.propose(
                        LanInbox.Offer(
                            id = id,
                            deviceName = deviceName,
                            fileCount = count,
                            totalBytes = total,
                            at = System.currentTimeMillis(),
                            deviceId = senderId,
                            correlationId = correlationId
                        )
                    )
                    // The prompt closes itself after 60 s; this also settles the offer
                    // when no UI is collecting the prompt state.
                    serviceScope.launch {
                        delay(LanInbox.TRUST_WINDOW_MS + 250L)
                        LanInbox.expireStale()
                    }
                }
                keepAlive(POST_OFFER_GRACE_MS)
                call.respondText(
                    JSONObject()
                        .put("id", id)
                        .put("sessionId", correlationId)
                        .put("correlationId", correlationId)
                        .toString(),
                    ContentType.Application.Json
                )
            }

            // Step 2: the sender polls until the answer is in.
            get("/api/peer/offer/{id}") {
                val id = call.parameters["id"].orEmpty()
                val decision = LanInbox.decision(id)
                if (decision != null) LanInbox.touchOffer(id)
                val state = when (decision) {
                    true -> "accepted"
                    false -> "rejected"
                    null -> "pending"
                }
                call.respondText(
                    JSONObject().put("state", state).toString(),
                    ContentType.Application.Json
                )
            }

            // Step 3: one file per request, streamed straight into Downloads/Kineto.
            post("/api/peer/file/{id}") {
                val id = call.parameters["id"].orEmpty()
                if (LanInbox.decision(id) != true) {
                    call.respondText(
                        "This transfer was not accepted.",
                        status = HttpStatusCode.Forbidden
                    )
                    return@post
                }
                if (!LanInbox.canAcceptFile(id)) {
                    call.respondText(
                        JSONObject()
                            .put("error", "This transfer already received all of its files.")
                            .toString(),
                        contentType = ContentType.Application.Json,
                        status = HttpStatusCode.Conflict
                    )
                    return@post
                }
                val rawPeerName = call.request.queryParameters["name"] ?: "received-file"
                if (!LanInbox.isSafeIncomingName(rawPeerName)) {
                    call.respondText(
                        "That file name is not allowed.",
                        status = HttpStatusCode.BadRequest
                    )
                    return@post
                }
                val name = sanitizeFileName(rawPeerName)
                AppPreferences.ensureLoaded(this@KinetoServerService)
                // Chunked uploads carry the declared size in X-Kineto-Expected-Size so
                // the receiver can still reject a truncated file.
                val expected = call.request.headers[HttpHeaders.ContentLength]
                    ?.toLongOrNull()
                    ?.takeIf { it > 0L }
                    ?: call.request.headers["X-Kineto-Expected-Size"]
                        ?.toLongOrNull()
                        ?.takeIf { it > 0L }
                    ?: 0L
                if (expected > MAX_UPLOAD_BYTES) {
                    call.respondText(
                        "That file is too large.",
                        status = HttpStatusCode.PayloadTooLarge
                    )
                    return@post
                }
                if (expected > 0L) {
                    val freeBytes = runCatching {
                        StatFs(filesDir.absolutePath).availableBytes
                    }.getOrDefault(Long.MAX_VALUE)
                    if (expected + MIN_FREE_AFTER_UPLOAD_BYTES > freeBytes) {
                        call.respondText(
                            "Not enough free space on the phone.",
                            status = HttpStatusCode.InsufficientStorage
                        )
                        return@post
                    }
                }
                LanInbox.touchOffer(id)
                val correlationId = LanInbox.correlationId(id)
                NearbyTransferManager.markLanReceiveFlowing(name, expected, correlationId)
                val transfer = ActiveTransfer(
                    name = name,
                    outgoing = false,
                    totalBytes = expected,
                    peerReceive = true,
                    notificationKey = "peer:$correlationId:${transferSeq.incrementAndGet()}:$name",
                    senderName = LanInbox.deviceName(id)
                )
                beginTransfer(transfer)
                var received = 0L
                var lastReport = 0L
                var lastOfferTouch = 0L
                val receiveDeadline = SystemClock.elapsedRealtime() + PEER_RECEIVE_MAX_MS
                val savedResult = try {
                    val result = NearbyFileStore.save(
                        this@KinetoServerService,
                        name,
                        ProgressInputStream(
                            call.receiveChannel().toInputStream(),
                            expectedSize = expected,
                            maxBytes = MAX_UPLOAD_BYTES
                        ) { bytes ->
                            if (transfer.cancelled) throw java.io.IOException("Transfer stopped")
                            val now = SystemClock.elapsedRealtime()
                            if (now > receiveDeadline) {
                                throw java.io.IOException("The upload timed out.")
                            }
                            received = bytes
                            reportTransferProgress(transfer, bytes)
                            // One state copy per 100 ms is enough for the HUD; the exact
                            // final value is sent below.
                            if (now - lastReport >= PROGRESS_INTERVAL_MS) {
                                lastReport = now
                                NearbyTransferManager.reportLanReceive(bytes, correlationId)
                            }
                            if (now - lastOfferTouch >= 1_000L) {
                                lastOfferTouch = now
                                LanInbox.touchOffer(id)
                            }
                        },
                        AppPreferences.skipIdenticalFiles.value,
                        expectedSize = expected,
                        treeUri = AppPreferences.saveTree(this@KinetoServerService)
                    )
                    // Send the exact final value, whatever the throttle did above.
                    NearbyTransferManager.reportLanReceive(received, correlationId)
                    result
                } catch (e: Exception) {
                    if (transfer.cancelled) {
                        Log.d(TAG, "Wi-Fi receive stopped by user")
                    } else {
                        Log.w(TAG, "Wi-Fi upload failed: ${e.message}")
                    }
                    null
                }
                LanInbox.touchOffer(id)
                val savedOk = savedResult?.let {
                    (it.uri != null || it.skippedAsDuplicate)
                } == true
                if (savedOk && !transfer.cancelled) {
                    // Count only a file that actually finished saving (or an identical
                    // copy whose bytes were verified on disk) toward completion.
                    LanInbox.recordReceivedFile(id, savedResult?.sizeBytes ?: received)
                }
                finishTransfer(transfer, savedOk && !transfer.cancelled)
                val saved = savedResult
                val uri = saved?.uri
                if (uri != null) {
                    NearbyTransferManager.showMessage("Received $name over Wi-Fi")
                    val receivedItem = QueuedItem(
                        fileName = name,
                        mimeType = NearbyFileStore.mimeFor(name),
                        sizeBytes = saved.sizeBytes,
                        contentUri = uri,
                        status = QueuedItem.STATUS_RECEIVED,
                        bytesTransferred = saved.sizeBytes,
                        source = QueuedItem.SOURCE_PHONE
                    )
                    TransferQueueRepository.enqueue(receivedItem)
                    HistoryStore.record(
                        this@KinetoServerService,
                        receivedItem,
                        QueuedItem.STATUS_RECEIVED,
                        HistoryStore.DIR_RECEIVED,
                        "Wi-Fi"
                    )
                    call.respondText(
                        JSONObject().put("saved", name).toString(),
                        ContentType.Application.Json
                    )
                } else if (saved?.skippedAsDuplicate == true) {
                    call.respondText(
                        JSONObject().put("skipped", saved.duplicateOf ?: name).toString(),
                        ContentType.Application.Json
                    )
                } else {
                    call.respondText(
                        "Could not save the file on the phone.",
                        status = HttpStatusCode.InternalServerError
                    )
                }
            }

            // Step 4: verify every offered file/byte arrived, then settle the animation.
            post("/api/peer/done/{id}") {
                val id = call.parameters["id"].orEmpty()
                val capped = call.readBodyCapped(4096L)
                if (capped.tooLarge) {
                    call.respondText(
                        JSONObject().put("ok", false).put("verified", false)
                            .put("error", "That request is too large.").toString(),
                        contentType = ContentType.Application.Json,
                        status = HttpStatusCode.PayloadTooLarge
                    )
                    return@post
                }
                val body = runCatching { JSONObject(capped.text ?: "") }.getOrNull()
                val accepted = LanInbox.decision(id) == true
                if (!accepted) {
                    LanInbox.forget(id)
                    call.respondText(
                        JSONObject().put("ok", false).put("verified", false)
                            .put("error", "This transfer was not accepted.").toString(),
                        contentType = ContentType.Application.Json,
                        status = HttpStatusCode.Conflict
                    )
                    return@post
                }
                val expectedSession = LanInbox.correlationId(id)
                val requestedSession = body?.optString("sessionId").orEmpty().trim()
                if (requestedSession.isNotEmpty() && expectedSession.isNotBlank() &&
                    requestedSession != expectedSession
                ) {
                    LanInbox.forget(id)
                    call.respondText(
                        JSONObject().put("ok", false).put("verified", false)
                            .put("error", "The transfer session did not match.").toString(),
                        contentType = ContentType.Application.Json,
                        status = HttpStatusCode.Conflict
                    )
                    return@post
                }
                LanInbox.touchOffer(id)
                val completion = LanInbox.verifyComplete(id)
                LanInbox.forget(id)
                val correlationId = expectedSession.ifBlank { id }
                if (completion.complete) {
                    NearbyTransferManager.finishLanReceive(true, null, correlationId)
                    call.respondText(
                        JSONObject()
                            .put("ok", true)
                            .put("verified", true)
                            .put("receivedFiles", completion.receivedFiles)
                            .put("expectedFiles", completion.expectedFiles)
                            .put("receivedBytes", completion.receivedBytes)
                            .put("expectedBytes", completion.expectedBytes)
                            .toString(),
                        ContentType.Application.Json
                    )
                } else {
                    val note = "The transfer did not finish: received " +
                        "${completion.receivedFiles} of ${completion.expectedFiles} files " +
                        "(${completion.receivedBytes} of ${completion.expectedBytes} bytes)."
                    NearbyTransferManager.finishLanReceive(false, note, correlationId)
                    call.respondText(
                        JSONObject()
                            .put("ok", false)
                            .put("verified", false)
                            .put("error", note)
                            .put("receivedFiles", completion.receivedFiles)
                            .put("expectedFiles", completion.expectedFiles)
                            .put("receivedBytes", completion.receivedBytes)
                            .put("expectedBytes", completion.expectedBytes)
                            .toString(),
                        contentType = ContentType.Application.Json,
                        status = HttpStatusCode.Conflict
                    )
                }
            }

            // Keyboard triage: dismiss one item from the PC section of the queue.
            post("/api/remove") {
                if (!pcBrowserAllowed()) {
                    call.respondText(pcBrowserClosedText(), status = HttpStatusCode.NotFound)
                    return@post
                }
                if (!authorize(call)) return@post
                val capped = call.readBodyCapped(4096L)
                if (capped.tooLarge) {
                    call.respondText("That request is too large.", status = HttpStatusCode.PayloadTooLarge)
                    return@post
                }
                val id = runCatching { JSONObject(capped.text ?: "").optString("id") }
                    .getOrNull().orEmpty()
                val item = TransferQueueRepository.queue.value.firstOrNull {
                    it.id == id && (it.source == QueuedItem.SOURCE_PC || it.shared)
                }
                if (item == null) {
                    call.respondText(
                        "This file is no longer in the queue.",
                        status = HttpStatusCode.NotFound
                    )
                    return@post
                }
                TransferQueueRepository.remove(id)
                call.respondText("Removed")
            }

            // Clear the PC section; phone-to-phone items on the Phone tab stay.
            post("/api/clear") {
                if (!pcBrowserAllowed()) {
                    call.respondText(pcBrowserClosedText(), status = HttpStatusCode.NotFound)
                    return@post
                }
                if (!authorize(call)) return@post
                val capped = call.readBodyCapped(1024L)
                if (capped.tooLarge) {
                    call.respondText("That request is too large.", status = HttpStatusCode.PayloadTooLarge)
                    return@post
                }
                TransferQueueRepository.clearSource(QueuedItem.SOURCE_PC)
                call.respondText("Queue cleared")
            }
        }
    }

    /**
     * Receives a video sequentially into a temp `.part` file, publishes progress to the
     * local Range proxy/player, then either keeps it Streaming-only or saves it to
     * Downloads/Kineto and queues the receipt.
     */
    private suspend fun ApplicationCall.receiveVideoUpload(
        rawName: String,
        totalBytes: Long,
        streamMode: Boolean
    ) {
        val safeName = sanitizeFileName(rawName)
        val mime = guessMimeType(safeName)
        val transfer = ActiveTransfer(
            name = safeName,
            outgoing = false,
            totalBytes = totalBytes,
            notificationKey = "video:${transferSeq.incrementAndGet()}:$safeName"
        )
        beginTransfer(transfer)
        val handle = VideoTransferCoordinator.beginSession(
            this@KinetoServerService,
            safeName,
            mime,
            totalBytes,
            if (streamMode) "stream" else "download"
        )
        if (handle == null) {
            finishTransfer(transfer, false)
            respondText(
                "Could not start the video player.",
                status = HttpStatusCode.InternalServerError
            )
            return
        }
        var received = 0L
        var lastPush = 0L
        val ok = try {
            val input = receiveChannel().toInputStream()
            handle.file.outputStream().use { output ->
                val buffer = ByteArray(BUFFER_SIZE)
                while (true) {
                    if (transfer.cancelled) throw java.io.IOException("Transfer stopped")
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    received += read
                    reportTransferProgress(transfer, received)
                    val now = SystemClock.elapsedRealtime()
                    val complete = totalBytes > 0L && received >= totalBytes
                    if (now - lastPush >= 180L || complete) {
                        lastPush = now
                        VideoTransferCoordinator.onBytes(handle.id, received)
                    }
                }
                output.flush()
            }
            received > 0L && (totalBytes <= 0L || received >= totalBytes)
        } catch (e: Exception) {
            if (transfer.cancelled) {
                Log.d(TAG, "Video upload stopped by user")
            } else {
                Log.e(TAG, "Video upload failed", e)
            }
            false
        }
        if (!ok) {
            VideoTransferCoordinator.complete(handle.id, false, received)
            VideoTransferCoordinator.discardFailedFile(handle.id)
            finishTransfer(transfer, false)
            respondText(
                "Could not receive the video on the phone.",
                status = HttpStatusCode.InternalServerError
            )
            return
        }
        if (streamMode) {
            VideoTransferCoordinator.complete(handle.id, true, received)
            finishTransfer(transfer, true)
            respondText(
                JSONObject().put("streamed", safeName).toString(),
                ContentType.Application.Json
            )
            return
        }
        val saved = try {
            saveUpload(rawName, expectedSize = received) { handle.file.inputStream() }
        } catch (e: Exception) {
            Log.e(TAG, "Could not save the video", e)
            null
        }
        if (saved == null) {
            VideoTransferCoordinator.complete(handle.id, false, received)
            VideoTransferCoordinator.discardFailedFile(handle.id)
            finishTransfer(transfer, false)
            respondText(
                "Could not save the file on the phone.",
                status = HttpStatusCode.InternalServerError
            )
            return
        }
        // Publish success only after the copy in Downloads is committed.
        VideoTransferCoordinator.complete(handle.id, true, received)
        finishTransfer(transfer, true)
        val uploaded = QueuedItem(
            fileName = saved.name,
            mimeType = guessMimeType(saved.name),
            sizeBytes = saved.sizeBytes,
            contentUri = saved.uri,
            status = QueuedItem.STATUS_RECEIVED,
            bytesTransferred = saved.sizeBytes,
            source = QueuedItem.SOURCE_PC
        )
        TransferQueueRepository.enqueue(uploaded)
        HistoryStore.record(
            this@KinetoServerService,
            uploaded,
            QueuedItem.STATUS_RECEIVED,
            HistoryStore.DIR_RECEIVED,
            "Browser"
        )
        respondText(
            JSONObject().put("saved", saved.name).toString(),
            ContentType.Application.Json
        )
    }

    /**
     * The server listens on 0.0.0.0. Phone-to-phone endpoints stay open while
     * receiving is on. The PC page is open only while the PC server is on.
     */
    private fun pcBrowserAllowed(): Boolean = TransferQueueRepository.serverRunning.value

    private fun pcBrowserClosedText(): String =
        "Turn on the Kineto server to use the PC page."

    /**
     * The PC browser's persistent id. It travels in the X-Kineto-Client-Id header, or as
     * the `cid` query parameter for downloads and streams that the browser opens as plain
     * links (which cannot carry custom headers). Missing on older clients, which fall
     * back to the session PIN.
     */
    private fun clientIdOf(call: ApplicationCall): String {
        val fromHeader = call.request.headers["X-Kineto-Client-Id"]?.trim().orEmpty()
        val raw = fromHeader.ifEmpty {
            call.request.queryParameters["cid"]?.trim().orEmpty()
        }
        return raw.take(128)
    }

    private fun clientNameOf(call: ApplicationCall): String {
        val given = call.request.headers["X-Kineto-Client-Name"]?.trim().orEmpty()
        if (given.isNotEmpty()) return given.take(40)
        val ua = call.request.headers[HttpHeaders.UserAgent].orEmpty()
        val browser = when {
            ua.contains("Edg/") -> "Edge"
            ua.contains("OPR/") -> "Opera"
            ua.contains("Firefox/") -> "Firefox"
            ua.contains("Chrome/") -> "Chrome"
            ua.contains("Safari/") -> "Safari"
            else -> "Browser"
        }
        val os = when {
            ua.contains("Windows") -> "Windows"
            ua.contains("Mac OS X") || ua.contains("Macintosh") -> "macOS"
            ua.contains("Android") -> "Android"
            ua.contains("iPhone") || ua.contains("iPad") -> "iOS"
            ua.contains("Linux") -> "Linux"
            else -> ""
        }
        return if (os.isEmpty()) "Browser" else "$browser on $os"
    }

    /**
     * Validates the PIN, applies escalating lockouts for repeated wrong guesses and
     * writes the error response itself. Returns true when the request may continue.
     */
    /** Reads the session token from the HttpOnly cookie, a header or a query fallback. */
    private fun tokenOf(call: ApplicationCall): String {
        val cookie = call.request.cookies[ServerAuth.COOKIE_NAME]?.trim().orEmpty()
        if (cookie.isNotEmpty()) return cookie
        val header = call.request.headers[ServerAuth.HEADER_NAME]?.trim().orEmpty()
        if (header.isNotEmpty()) return header
        return call.request.queryParameters["token"]?.trim().orEmpty()
    }

    private fun setSessionCookie(
        call: ApplicationCall,
        token: String,
        session: ServerAuth.Session
    ) {
        val maxAge = when (session.mode) {
            ServerAuth.MODE_TRUSTED -> 30L * 24 * 60 * 60
            ServerAuth.MODE_GUEST ->
                ((session.expiresAt - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)
            else -> null
        }
        // Trusted Device uses SameSite=Strict. Ephemeral modes use Lax. Secure is set
        // for direct TLS and for requests forwarded by TlsRelay (X-Forwarded-Proto).
        val sameSite = if (session.mode == ServerAuth.MODE_TRUSTED) "Strict" else "Lax"
        val parts = mutableListOf(
            "${ServerAuth.COOKIE_NAME}=$token",
            "Path=/",
            "HttpOnly",
            "SameSite=$sameSite"
        )
        if (maxAge != null) parts.add("Max-Age=$maxAge")
        if (isHttpsRequest(call)) {
            parts.add("Secure")
        }
        val existing = call.response.headers[HttpHeaders.SetCookie]
        call.response.header(
            HttpHeaders.SetCookie,
            if (existing.isNullOrBlank()) parts.joinToString("; ") else existing
        )
    }

    /**
     * Origin / CSRF guard for state-changing routes and WebSocket upgrades. No Origin
     * header (curl, native callers, direct navigation) passes. A present Origin must
     * match the request Host, so same-origin Wi-Fi and USB tethering requests pass,
     * while unrelated browser tabs are rejected.
     */
    private fun originAllowed(call: ApplicationCall): Boolean {
        val origin = call.request.headers[HttpHeaders.Origin]?.trim().orEmpty()
        if (origin.isEmpty()) return true
        if (origin == "null") return false
        val hostHeader = call.request.headers[HttpHeaders.Host]?.trim().orEmpty()
        if (hostHeader.isNotEmpty() && UsbLink.sameAuthority(origin, hostHeader)) return true
        val uri = runCatching { java.net.URI(origin) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase().orEmpty()
        if (scheme != "http" && scheme != "https") return false
        val host = uri.host?.trim().orEmpty()
        val port = if (uri.port > 0) uri.port else if (scheme == "https") 443 else 80
        if (port != httpPort && port != HTTPS_PORT) return false
        if (host == "127.0.0.1" || host == "localhost" || host == "::1") return true
        return host in localAddresses()
    }

    /**
     * When TLS is active and HTTPS is on, a browser hit on the plain HTTP port moves
     * to the HTTPS link. Requests that already came through the relay carry :8443 in
     * the Host header and pass through.
     */
    private suspend fun redirectHttpToHttps(call: ApplicationCall): Boolean {
        if (tlsRelay == null || !AppPreferences.useHttpsFor(this)) return false
        if (isHttpsRequest(call)) return false
        val hostHeader = call.request.headers[HttpHeaders.Host]?.trim().orEmpty()
        if (hostHeader.isEmpty()) return false
        val host = if (hostHeader.startsWith("[")) {
            hostHeader.substringBefore("]") + "]"
        } else {
            hostHeader.substringBefore(':')
        }
        val port = hostHeader.substringAfter(':', "").toIntOrNull()
        if (port == HTTPS_PORT) return false
        call.respondRedirect("https://$host:$HTTPS_PORT${call.request.uri}", permanent = false)
        return true
    }

    private fun isLoopbackHost(host: String): Boolean =
        host == "127.0.0.1" || host == "::1" || host == "localhost"

    /** True for direct TLS or a request forwarded by the local HTTPS relay. */
    private fun isHttpsRequest(call: ApplicationCall): Boolean =
        call.request.origin.scheme.equals("https", ignoreCase = true) ||
            (isLoopbackHost(call.request.origin.remoteHost) &&
                call.request.headers["X-Forwarded-Proto"]?.equals("https", ignoreCase = true) == true)

    /**
     * When HTTPS is active, plain HTTP API calls are redirected (GET/HEAD) or
     * rejected. Phone-to-phone /api/peer routes stay on plain HTTP by design.
     */
    private suspend fun requireHttpsForApi(call: ApplicationCall): Boolean {
        if (tlsRelay == null || !AppPreferences.useHttpsFor(this)) return false
        if (isHttpsRequest(call)) return false
        val path = call.request.uri.substringBefore('?')
        if (!path.startsWith("/api/") || path.startsWith("/api/peer/")) return false
        val method = call.request.httpMethod.value.uppercase()
        if (method == "GET" || method == "HEAD") {
            val hostHeader = call.request.headers[HttpHeaders.Host]?.trim().orEmpty()
            if (hostHeader.isNotEmpty()) {
                val host = if (hostHeader.startsWith("[")) {
                    hostHeader.substringBefore("]") + "]"
                } else {
                    hostHeader.substringBefore(':')
                }
                val port = hostHeader.substringAfter(':', "").toIntOrNull()
                if (port != HTTPS_PORT) {
                    call.respondRedirect(
                        "https://$host:$HTTPS_PORT${call.request.uri}",
                        permanent = false
                    )
                    return true
                }
            }
        }
        call.response.header(HttpHeaders.CacheControl, "no-store")
        call.respondText(
            "Use the HTTPS link for API calls.",
            status = HttpStatusCode.UpgradeRequired
        )
        return true
    }

    /** Byte-capped request body read that also works for chunked requests. */
    private class CappedBody(val text: String?, val tooLarge: Boolean)

    private suspend fun ApplicationCall.readBodyCapped(maxBytes: Long): CappedBody {
        return try {
            val input = receiveChannel().toInputStream()
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            var total = 0L
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > maxBytes) return CappedBody(null, tooLarge = true)
                out.write(buffer, 0, read)
            }
            CappedBody(out.toString("UTF-8"), tooLarge = false)
        } catch (e: Exception) {
            CappedBody(null, tooLarge = false)
        }
    }

    /** Session token check used by every protected PC route and WebSocket upgrade. */
    private suspend fun authorize(call: ApplicationCall): Boolean {
        if (requireHttpsForApi(call)) return false
        if (!originAllowed(call)) {
            call.respondText("Cross-origin request blocked.", status = HttpStatusCode.Forbidden)
            return false
        }
        val session = ServerAuth.validate(this@KinetoServerService, tokenOf(call))
        if (session == null) {
            call.respond(HttpStatusCode.Unauthorized)
            return false
        }
        lastActivityMs = SystemClock.elapsedRealtime()
        return true
    }

    private fun normalizePin(raw: String): String? {
        val clean = raw.trim().replace(Regex("\\s+"), "")
        return clean.takeIf { it.length == 4 && it.all { ch -> ch in '0'..'9' } }
    }

    private fun transportLabelFor(call: ApplicationCall): String {
        val remote = call.request.origin.remoteHost
        if (isLoopbackHost(remote)) return "USB (ADB reverse)"
        val host = call.request.headers[HttpHeaders.Host]
            ?.substringBefore(':')
            ?.trim('[', ']')
            .orEmpty()
        val status = runCatching { NetworkMonitor(this).currentStatus() }.getOrNull()
        return if (status?.isUsbTethering == true &&
            (host.isEmpty() || host == status.ipAddress)
        ) {
            "USB tether"
        } else {
            "Wi-Fi/LAN"
        }
    }

    private fun clientAddress(call: ApplicationCall): String = try {
        val remote = call.request.origin.remoteHost
        val loopback = isLoopbackHost(remote)
        // Only trust X-Forwarded-For when the hop is the local HTTPS relay.
        val forwarded = if (loopback) {
            call.request.headers["X-Forwarded-For"]
                ?.substringBefore(',')
                ?.trim()
                .orEmpty()
        } else {
            ""
        }
        forwarded.ifEmpty { remote }
    } catch (e: Exception) {
        "unknown"
    }

    private suspend fun respondJson(
        call: ApplicationCall,
        status: HttpStatusCode,
        body: JSONObject
    ) {
        call.response.header(HttpHeaders.CacheControl, "no-store")
        call.respondText(body.toString(), ContentType.Application.Json, status)
    }

    private suspend fun clipboardAllowed(call: ApplicationCall): Boolean {
        if (!ClipboardHandoff.isEnabledForPc(this)) {
            call.respondText(
                "Clipboard sync is off on the phone.",
                status = HttpStatusCode.Forbidden
            )
            return false
        }
        val session = ServerAuth.validate(this, tokenOf(call))
        if (session != null && !session.clipboardSync) {
            call.respondText(
                "Clipboard sync is off for this session.",
                status = HttpStatusCode.Forbidden
            )
            return false
        }
        return true
    }

    /**
     * Handles POST /api/auth/unlock. It writes its own response every time.
     * Status codes: 200 ok, 202 waiting for phone approval, 400 malformed request,
     * 401 wrong PIN, 403 origin or phone denial, 429 rate limited.
     */
    private suspend fun handleUnlock(call: ApplicationCall) {
        if (requireHttpsForApi(call)) return
        if (!pcBrowserAllowed()) {
            respondJson(call, HttpStatusCode.NotFound, JSONObject().put("ok", false).put("error", "server_off"))
            return
        }
        if (!originAllowed(call)) {
            respondJson(call, HttpStatusCode.Forbidden, JSONObject().put("ok", false).put("error", "origin_blocked"))
            return
        }
        val declared = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
        if (declared != null && declared > 8 * 1024L) {
            respondJson(call, HttpStatusCode.PayloadTooLarge, JSONObject().put("ok", false).put("error", "too_large"))
            return
        }
        val capped = call.readBodyCapped(8 * 1024L)
        if (capped.tooLarge) {
            respondJson(call, HttpStatusCode.PayloadTooLarge, JSONObject().put("ok", false).put("error", "too_large"))
            return
        }
        val body = runCatching { JSONObject(capped.text ?: "") }.getOrNull()
        if (body == null) {
            Log.w(TAG, "Unlock rejected: malformed request")
            respondJson(call, HttpStatusCode.BadRequest, JSONObject().put("ok", false).put("error", "malformed_request").put("message", "Send a JSON body."))
            return
        }
        val modeRaw = body.optString("mode").trim().lowercase()
        val remember = body.optBoolean("remember", false)
        val mode = when {
            ServerAuth.isValidMode(modeRaw) -> modeRaw
            modeRaw.isNotEmpty() -> {
                Log.w(TAG, "Unlock rejected: unknown mode")
                respondJson(call, HttpStatusCode.BadRequest, JSONObject().put("ok", false).put("error", "invalid_mode").put("message", "Unknown trust mode."))
                return
            }
            remember -> ServerAuth.MODE_TRUSTED
            else -> ServerAuth.MODE_PIN
        }
        val clientId = body.optString("clientId").trim().ifEmpty { clientIdOf(call) }.take(128)
        val clientName = body.optString("clientName").trim().ifEmpty { clientNameOf(call) }.take(40)
        val rawPin = body.optString("pin")
        val pin = if (rawPin.isBlank()) "" else normalizePin(rawPin).orEmpty()
        if (rawPin.isNotBlank() && pin.isEmpty()) {
            Log.w(TAG, "Unlock rejected: malformed PIN from ${clientAddress(call)}")
            respondJson(call, HttpStatusCode.BadRequest, JSONObject().put("ok", false).put("error", "malformed_pin").put("message", "The PIN must have 4 digits."))
            return
        }
        val clipboardRequested = body.optBoolean("clipboardSync", false)
        val client = clientAddress(call)
        val now = System.currentTimeMillis()
        val state = failedAttempts.getOrPut(client) { AttemptState() }
        val blockedFor = synchronized(state) {
            if (state.blockedUntil > now) state.blockedUntil - now else 0L
        }
        if (blockedFor > 0) {
            val seconds = (blockedFor / 1000 + 1).toInt()
            call.response.header(HttpHeaders.RetryAfter, seconds.toString())
            respondJson(
                call,
                HttpStatusCode.TooManyRequests,
                JSONObject()
                    .put("ok", false)
                    .put("error", "rate_limited")
                    .put("rotated", false)
                    .put("retryAfter", seconds)
                    .put("message", "Too many wrong PINs. Wait $seconds s.")
            )
            return
        }
        val expected = TransferQueueRepository.sessionPin.value
        val trustedClient = clientId.isNotEmpty() &&
            LanInbox.isClientTrusted(this, clientId)
        val pinOk = pin.isNotEmpty() && pin == expected
        if (!pinOk) {
            // An approved Trusted Device may enter without a PIN. A PIN that is sent
            // must still match, so an old trust entry can never mask a wrong PIN.
            if (trustedClient && mode == ServerAuth.MODE_TRUSTED && rawPin.isBlank()) {
                synchronized(state) {
                    state.failures = 0
                    state.blockedUntil = 0L
                }
            } else if (rawPin.isBlank()) {
                Log.w(TAG, "Unlock rejected: PIN missing from $client")
                respondJson(call, HttpStatusCode.Unauthorized, JSONObject().put("ok", false).put("error", "invalid_pin").put("message", "Enter the 4-digit PIN shown in the app."))
                return
            } else {
                var rotatePin = false
                var lockoutMs = 0L
                synchronized(state) {
                    state.failures++
                    if (state.failures >= MAX_FAILED_ATTEMPTS) {
                        val over = state.failures - MAX_FAILED_ATTEMPTS
                        lockoutMs = (BASE_LOCKOUT_MS * (1L shl over.coerceIn(0, 4)))
                            .coerceAtMost(MAX_LOCKOUT_MS)
                        state.blockedUntil = now + lockoutMs
                        if (state.failures == MAX_FAILED_ATTEMPTS) rotatePin = true
                    }
                }
                if (rotatePin) {
                    TransferQueueRepository.regeneratePin()
                    ClipboardHandoff.clear()
                    Log.w(TAG, "PIN rotated after repeated wrong attempts from $client")
                }
                if (lockoutMs > 0L) {
                    val seconds = (lockoutMs / 1000).toInt().coerceAtLeast(1)
                    call.response.header(HttpHeaders.RetryAfter, seconds.toString())
                    respondJson(
                        call,
                        HttpStatusCode.TooManyRequests,
                        JSONObject()
                            .put("ok", false)
                            .put("error", "rate_limited")
                            .put("rotated", rotatePin)
                            .put("retryAfter", seconds)
                            .put(
                                "message",
                                if (rotatePin) {
                                    "Too many wrong PINs. Enter the new PIN from the app."
                                } else {
                                    "Too many wrong PINs. Wait $seconds s."
                                }
                            )
                    )
                    return
                }
                val left = (MAX_FAILED_ATTEMPTS - state.failures).coerceAtLeast(0)
                Log.w(TAG, "Unlock rejected: wrong PIN from $client ($left left)")
                respondJson(
                    call,
                    HttpStatusCode.Unauthorized,
                    JSONObject()
                        .put("ok", false)
                        .put("error", "invalid_pin")
                        .put("attemptsLeft", left)
                        .put("message", "PIN is not correct.")
                )
                return
            }
        } else {
            synchronized(state) {
                state.failures = 0
                state.blockedUntil = 0L
            }
        }
        if (failedAttempts.size > 128) {
            failedAttempts.keys
                .filter { key ->
                    key != client && failedAttempts[key]?.let {
                        it.failures == 0 && it.blockedUntil <= now
                    } == true
                }
                .forEach { key -> failedAttempts.remove(key) }
        }
        val issued = ServerAuth.issue(
            this,
            clientId,
            clientName,
            mode,
            clipboardRequested
        )
        if (issued == null) {
            respondJson(call, HttpStatusCode.InternalServerError, JSONObject().put("ok", false).put("error", "session_failed"))
            return
        }
        val (token, session) = issued
        lastActivityMs = SystemClock.elapsedRealtime()
        setSessionCookie(call, token, session)
        Log.d(TAG, "Unlocked ${session.mode} session for $client")
        respondJson(
            call,
            HttpStatusCode.OK,
            JSONObject()
                .put("ok", true)
                .put("mode", session.mode)
                .put("deviceName", deviceDisplayName(this@KinetoServerService))
                .put("expiresAt", session.expiresAt)
                .put(
                    "clipboardSync",
                    session.clipboardSync &&
                        ClipboardHandoff.isEnabledForPc(this)
                )
        )
    }

    /**
     * The Kineto logo, drawn once on the phone so the page needs no image file: the
     * white origami paper-plane "K" on a cobalt tile over midnight navy. The points
     * are the same ones the launcher icon uses, on its 108 unit grid.
     */
    private fun buildIconPng(): ByteArray {
        val size = 180
        val bitmap = android.graphics.Bitmap.createBitmap(
            size,
            size,
            android.graphics.Bitmap.Config.ARGB_8888
        )
        val canvas = android.graphics.Canvas(bitmap)
        canvas.drawColor(0xFF000000.toInt())

        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        paint.color = 0xFF1C1C1E.toInt()
        val inset = size * 0.06f
        canvas.drawRoundRect(
            inset,
            inset,
            size - inset,
            size - inset,
            size * 0.24f,
            size * 0.24f,
            paint
        )

        val unit = size / 108f
        fun polygon(target: android.graphics.Path, points: FloatArray) {
            target.moveTo(points[0] * unit, points[1] * unit)
            var index = 2
            while (index + 1 < points.size) {
                target.lineTo(points[index] * unit, points[index + 1] * unit)
                index += 2
            }
            target.close()
        }

        val mark = android.graphics.Path()
        mark.fillType = android.graphics.Path.FillType.EVEN_ODD
        polygon(
            mark,
            floatArrayOf(26f, 52f, 82f, 29f, 62f, 79f, 49f, 68f, 41f, 75f, 41f, 61f)
        )
        polygon(
            mark,
            floatArrayOf(
                48f, 40f, 52.5f, 40f, 52.5f, 52.2f, 62.5f, 42f, 68f, 42f,
                57.5f, 52.5f, 68.5f, 64.5f, 63f, 64.5f, 52.5f, 53.2f,
                52.5f, 64.5f, 48f, 64.5f
            )
        )
        paint.color = 0xFFFFFFFF.toInt()
        canvas.drawPath(mark, paint)

        val out = java.io.ByteArrayOutputStream()
        bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
        return out.toByteArray()
    }

    /** Final status derived from progress as well as the stored flag. */
    private fun effectiveStatus(item: QueuedItem): String {
        if (QueuedItem.isActive(item.status) && item.sizeBytes > 0L &&
            item.bytesTransferred >= item.sizeBytes
        ) {
            return if (item.shared && item.pcSent) {
                QueuedItem.STATUS_SENT
            } else {
                QueuedItem.STATUS_COMPLETED
            }
        }
        return item.status
    }

    /** Minimal JSON encoder so we do not need a serialization plugin. */
    private fun jsonFor(items: List<QueuedItem>): String {
        fun escape(value: String): String = buildString {
            for (ch in value) {
                when {
                    ch == '\\' -> append("\\\\")
                    ch == '"' -> append("\\\"")
                    ch == '\n' -> append("\\n")
                    ch == '\r' -> append("\\r")
                    ch == '\t' -> append("\\t")
                    ch < ' ' -> {
                        append("\\u")
                        append(ch.code.toString(16).padStart(4, '0'))
                    }

                    else -> append(ch)
                }
            }
        }
        val entries = items.joinToString(",") { item ->
            "{" +
                "\"id\":\"${escape(item.id)}\"," +
                "\"fileName\":\"${escape(item.fileName)}\"," +
                "\"mimeType\":\"${escape(item.mimeType)}\"," +
                "\"sizeBytes\":${item.sizeBytes}," +
                "\"totalBytes\":${item.sizeBytes}," +
                "\"status\":\"${escape(effectiveStatus(item))}\"," +
                "\"bytesTransferred\":${item.bytesTransferred}," +
                "\"bytesSent\":${item.bytesTransferred}," +
                "\"speedBps\":${item.speedBps}," +
                "\"etaSeconds\":${item.etaSeconds}," +
                "\"shared\":${item.shared}," +
                "\"pcSent\":${item.pcSent}," +
                "\"phoneSent\":${item.phoneSent}" +
                "}"
        }
        return "{\"count\":${items.size},\"items\":[$entries]}"
    }

    /** Exact byte size of a shared file, or 0 when the phone cannot read it. */
    private fun fileSize(uri: Uri, fallback: Long): Long {
        if (fallback > 0L) return fallback
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (index >= 0 && !cursor.isNull(index)) {
                            val size = cursor.getLong(index)
                            if (size > 0L) return size
                        }
                    }
                }
        } catch (e: Exception) {
            Log.w(TAG, "Could not read the size of $uri", e)
        }
        return try {
            contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
                ?.takeIf { it > 0L } ?: 0L
        } catch (e: Exception) {
            0L
        }
    }

    /** skip() may move fewer bytes than asked, so loop until the position is right. */
    private fun skipFully(input: InputStream, count: Long) {
        var remaining = count
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
                continue
            }
            if (input.read() < 0) return
            remaining--
        }
    }

    /** A real media type, so the browser knows how to play the file. */
    private fun streamMimeType(item: QueuedItem): String {
        val declared = item.mimeType
        if (declared.isNotBlank() && declared != "*/*" && !declared.endsWith("/*")) {
            return declared
        }
        val extension = item.fileName.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
            ?: "application/octet-stream"
    }

    private fun headerSafeName(name: String): String =
        name.replace("\"", "_").replace("\r", " ").replace("\n", " ").ifBlank { "file" }

    /**
     * Writes an uploaded stream to Downloads/Kineto (Android 10+) or to the app's
     * external download folder on older releases, where writing public Downloads needs
     * a storage permission.
     */
    private fun saveUpload(
        rawName: String,
        expectedSize: Long = 0L,
        open: () -> InputStream
    ): SavedUpload? {
        if (!LanInbox.isSafeIncomingName(rawName)) return null
        val name = sanitizeFileName(rawName)
        val mime = guessMimeType(name)
        AppPreferences.ensureLoaded(this)
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                // Same layout as phone-to-phone receives: Download/Kineto[/Subfolder].
                val relativePath = NearbyFileStore.receiveRelativePath(this, name, mime)
                var uri: Uri? = null
                var displayName = name
                var attempt = 0
                while (uri == null && attempt <= MAX_UPLOAD_NAME_RETRIES) {
                    displayName = if (attempt == 0) name else indexedUploadName(name, attempt)
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                        put(MediaStore.MediaColumns.MIME_TYPE, guessMimeType(displayName))
                        put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                    uri = try {
                        contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    } catch (e: Exception) {
                        Log.w(TAG, "Could not insert $displayName (attempt ${attempt + 1})", e)
                        null
                    }
                    attempt++
                }
                val target = uri ?: return null
                val written: Long? = try {
                    contentResolver.openOutputStream(target)?.use { output ->
                        open().use { input ->
                            copyUpload(input, output, expectedSize)
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Could not write $name", e)
                    null
                }
                if (written == null || written <= 0L ||
                    (expectedSize > 0L && written != expectedSize)
                ) {
                    runCatching { contentResolver.delete(target, null, null) }
                    return null
                }
                // Clear IS_PENDING only after the full body is on disk. A failed commit
                // removes the hidden row so no partial file stays behind.
                val committed = try {
                    contentResolver.update(
                        target,
                        ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                        null,
                        null
                    ) > 0
                } catch (e: Exception) {
                    Log.w(TAG, "Could not commit $displayName", e)
                    false
                }
                if (!committed) {
                    runCatching { contentResolver.delete(target, null, null) }
                    return null
                }
                val persisted = fileSize(target, written)
                if (persisted <= 0L || (expectedSize > 0L && persisted != expectedSize)) {
                    runCatching { contentResolver.delete(target, null, null) }
                    return null
                }
                SavedUpload(displayName, target, persisted)
            } else {
                val baseDir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: filesDir
                val dir = if (AppPreferences.autoOrganizeFiles(this)) {
                    File(baseDir, NearbyFileStore.resolveReceiveSubfolder(name, mime))
                } else {
                    baseDir
                }
                dir.mkdirs()
                val target = LanInbox.safeResolveInInbox(dir, name) ?: return null
                val finalFile = uniqueFile(dir, target.name)
                // Write to a .part file first, so a dropped transfer leaves no corrupt file.
                val part = File(dir, ".${finalFile.name}.part")
                try {
                    val written = part.outputStream().use { output ->
                        open().use { input ->
                            copyUpload(input, output, expectedSize)
                        }
                    }
                    if (written <= 0L) {
                        part.delete()
                        return null
                    }
                    if (!part.renameTo(finalFile)) {
                        part.copyTo(finalFile, overwrite = true)
                        part.delete()
                    }
                    val persisted = finalFile.length()
                    if (persisted <= 0L || persisted != written ||
                        (expectedSize > 0L && persisted != expectedSize)
                    ) {
                        part.delete()
                        finalFile.delete()
                        return null
                    }
                } catch (e: Exception) {
                    part.delete()
                    finalFile.delete()
                    throw e
                }
                SavedUpload(finalFile.name, Uri.fromFile(finalFile), finalFile.length())
            }
        } catch (e: Exception) {
            Log.e(TAG, "Could not save upload $name", e)
            null
        }
    }

    private fun indexedUploadName(name: String, index: Int): String {
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        return "$base ($index)$ext"
    }

    private fun sanitizeFileName(raw: String): String {
        val cleaned = raw.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[\\r\\n\\t\"\\\\:*?<>|]"), "_")
            .trim()
        val safe = cleaned.ifBlank { "upload" }
        if (safe.length <= 120) return safe
        val dot = safe.lastIndexOf('.')
        val ext = if (dot in 1 until safe.length - 1) safe.substring(dot) else ""
        return safe.substring(0, (120 - ext.length).coerceAtLeast(1)) + ext
    }

    private fun guessMimeType(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            ?: "application/octet-stream"
    }

    private fun uniqueFile(dir: File, name: String): File {
        var candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var index = 1
        while (candidate.exists()) {
            candidate = File(dir, "$base ($index)$ext")
            index++
        }
        return candidate
    }

    /** Counts bytes as the upload is saved so the notification can show progress. */
    private class ProgressInputStream(
        input: InputStream,
        private val expectedSize: Long = 0L,
        private val maxBytes: Long = Long.MAX_VALUE,
        private val onBytes: (Long) -> Unit
    ) : FilterInputStream(input) {
        private var total = 0L

        private fun track(count: Long) {
            total += count
            if (total > maxBytes) {
                throw java.io.IOException("Upload exceeds the size limit")
            }
            if (expectedSize > 0L && total > expectedSize) {
                throw java.io.IOException("Upload is larger than declared")
            }
            onBytes(total)
        }

        override fun read(): Int {
            val byte = super.read()
            if (byte >= 0) track(1L)
            return byte
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val read = super.read(buffer, offset, length)
            if (read > 0) track(read.toLong())
            return read
        }
    }

    /**
     * Copies an upload and fails on empty, short or oversized bodies. Returns the
     * exact number of bytes written.
     */
    private fun copyUpload(input: InputStream, output: OutputStream, expectedSize: Long): Long {
        val buffer = ByteArray(BUFFER_SIZE)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (read == 0) continue
            total += read
            if (expectedSize > 0L && total > expectedSize) {
                throw java.io.IOException("Upload is larger than declared")
            }
            output.write(buffer, 0, read)
        }
        output.flush()
        if (total <= 0L) {
            throw java.io.IOException("Empty upload")
        }
        if (expectedSize > 0L && total != expectedSize) {
            throw java.io.IOException("Incomplete upload: $total of $expectedSize bytes")
        }
        return total
    }

    private fun loadAsset(name: String): String? = try {
        assets.open(name).bufferedReader().use { it.readText() }
    } catch (e: Exception) {
        Log.e(TAG, "Could not load asset $name", e)
        null
    }

    /**
     * Loads the certificate that matches the current addresses, or makes a new one.
     * Returns true when the SSL context is ready.
     */
    private fun ensureCertificate(): Boolean {
        return try {
            val addresses = localAddresses()
            val existing = loadKeyStore()
            val store = if (existing != null && certificateCovers(existing, addresses)) {
                existing
            } else {
                createKeyStore(addresses)
            }
            val previousFingerprint = AppPreferences.certFingerprint.value
            val regenerated = existing == null || store !== existing
            keyStore = store
            sslContext = createSslContext(store)
            certificateFingerprint = fingerprintFor(store, CERT_ALIAS)
            if (regenerated && previousFingerprint.isNotBlank() &&
                previousFingerprint != certificateFingerprint
            ) {
                Log.d(TAG, "HTTPS certificate rotated; fingerprint changed")
                AppPreferences.setCertRotatedNotice(this, true)
            }
            AppPreferences.setCertFingerprint(this, certificateFingerprint.orEmpty())
            true
        } catch (e: Exception) {
            Log.e(TAG, "Could not prepare the HTTPS certificate", e)
            false
        }
    }

    /** Reads the stored keystore, or null when there is none yet. */
    private fun loadKeyStore(): KeyStore? {
        val keyFile = File(filesDir, KEY_FILE)
        if (!keyFile.exists()) return null
        return try {
            val store = KeyStore.getInstance("PKCS12")
            keyFile.inputStream().use { store.load(it, KEY_PASSWORD.toCharArray()) }
            if (store.getCertificate(CERT_ALIAS) == null) null else store
        } catch (e: Exception) {
            Log.w(TAG, "Could not read the stored HTTPS certificate", e)
            null
        }
    }

    /** True when the stored certificate lists every address and is still valid. */
    private fun certificateCovers(store: KeyStore, addresses: List<String>): Boolean {
        val certificate = store.getCertificate(CERT_ALIAS) as? X509Certificate ?: return false
        val validUntil = certificate.notAfter.time
        if (validUntil < System.currentTimeMillis() + 7L * 24 * 60 * 60 * 1000L) return false
        val listed = try {
            certificate.subjectAlternativeNames
                ?.filter { it.isNotEmpty() && it[0] == 7 }
                ?.mapNotNull { it.getOrNull(1)?.toString() }
                ?.toSet()
                .orEmpty()
        } catch (e: Exception) {
            emptySet<String>()
        }
        return addresses.isNotEmpty() && addresses.all { it in listed }
    }

    /** Makes a new self-signed certificate for these addresses and stores it. */
    private fun createKeyStore(addresses: List<String>): KeyStore {
        val keyPair = KeyPairGenerator.getInstance("RSA")
            .apply { initialize(2048) }
            .generateKeyPair()
        val now = Date()
        val notBefore = Date(now.time - 24L * 60 * 60 * 1000L)
        val notAfter = Date(now.time + 730L * 24 * 60 * 60 * 1000L)

        val der = LocalCertificate.createSelfSigned(
            keyPair,
            "Kineto",
            notBefore,
            notAfter,
            addresses
        )
        val certificate = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(der))

        val store = KeyStore.getInstance("PKCS12")
        store.load(null, null)
        store.setKeyEntry(
            CERT_ALIAS,
            keyPair.private,
            KEY_PASSWORD.toCharArray(),
            arrayOf(certificate)
        )
        val keyFile = File(filesDir, KEY_FILE)
        keyFile.outputStream().use { store.store(it, KEY_PASSWORD.toCharArray()) }
        Log.d(TAG, "Created a new HTTPS certificate for ${addresses.joinToString()}")
        return store
    }

    /** Every IPv4 address the PC could use to reach this phone. */
    private fun localAddresses(): List<String> {
        val result = mutableListOf<String>()
        try {
            for (networkInterface in NetworkInterface.getNetworkInterfaces()) {
                if (!networkInterface.isUp || networkInterface.isLoopback) continue
                for (address in networkInterface.inetAddresses) {
                    if (address is Inet4Address &&
                        !address.isLoopbackAddress &&
                        !address.isLinkLocalAddress
                    ) {
                        val text = address.hostAddress ?: continue
                        if (text !in result) result += text
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not list the phone addresses", e)
        }
        return result
    }

    private fun createSslContext(keyStore: KeyStore): SSLContext {
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(keyStore, KEY_PASSWORD.toCharArray())
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        tmf.init(keyStore)
        return SSLContext.getInstance("TLS")
            .apply { init(kmf.keyManagers, tmf.trustManagers, null) }
    }

    private fun fingerprintFor(keyStore: KeyStore, alias: String): String {
        val certificate = keyStore.getCertificate(alias) ?: return ""
        return try {
            LocalCertificate.sha256Fingerprint(certificate.encoded)
        } catch (e: Exception) {
            Log.w(TAG, "Could not hash the certificate", e)
            ""
        }
    }

    private fun buildNotification(): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, KinetoServerService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val turnOffReceiveIntent = PendingIntent.getService(
            this,
            4,
            Intent(this, KinetoServerService::class.java).setAction(ACTION_TURN_OFF_RECEIVING),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopTransferIntent = PendingIntent.getService(
            this,
            5,
            Intent(this, KinetoServerService::class.java).setAction(ACTION_STOP_TRANSFER),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val pcOn = TransferQueueRepository.serverRunning.value
        val builder = NotificationCompat.Builder(
            this,
            ReceiverNotifications.Slot.SERVER.channelId
        )
            .setSmallIcon(com.example.kineto.R.drawable.ic_stat_kineto)
            .setColor(0xFFFFFFFF.toInt())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(openApp)
        val transfer = activeTransfer
        val transferRunning = transfer != null && !transfer.completed && !transfer.failed
        if (transferRunning) {
            builder.addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Stop",
                stopTransferIntent
            )
            builder.addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                if (pcOn) "Stop server" else "Turn off",
                if (pcOn) stopIntent else turnOffReceiveIntent
            )
        } else if (pcOn) {
            builder.addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Stop server",
                stopIntent
            )
        } else {
            builder.addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Turn off",
                turnOffReceiveIntent
            )
        }

        if (transfer != null) {
            val percent = if (transfer.totalBytes > 0L) {
                ((transfer.bytes * 100L) / transfer.totalBytes).toInt().coerceIn(0, 100)
            } else {
                0
            }
            val peerName = transfer.senderName.trim().ifBlank { "Kineto phone" }
            val title = when {
                transfer.failed -> "Transfer failed"
                transfer.completed ->
                    if (transfer.outgoing) {
                        "File sent to PC"
                    } else if (transfer.peerReceive) {
                        "File received from $peerName"
                    } else {
                        "File received from PC"
                    }

                transfer.outgoing -> "Sending to PC"
                transfer.peerReceive -> "Receiving from $peerName"
                else -> "Receiving from PC"
            }
            val text = when {
                transfer.failed -> "${transfer.name} · tap to open Kineto"
                transfer.completed ->
                    if (transfer.outgoing) {
                        "${transfer.name} · saved on your PC"
                    } else {
                        "${transfer.name} · saved to Downloads/Kineto"
                    }

                transfer.totalBytes > 0L -> buildString {
                    append("${transfer.name} · $percent% · ")
                    append("${TransferFormat.bytes(transfer.bytes)} of ${TransferFormat.bytes(transfer.totalBytes)}")
                    if (transfer.speedBps > 0L) {
                        append(" · ${TransferFormat.perSecond(transfer.speedBps)}")
                    }
                    if (transfer.etaSeconds > 0L) {
                        append(" · ETA ${TransferFormat.eta(transfer.etaSeconds)}")
                    } else if (transfer.bytes < transfer.totalBytes && !transfer.completed) {
                        append(" · ETA Calculating...")
                    }
                }

                else -> "${transfer.name} · ${TransferFormat.bytes(transfer.bytes)}"
            }
            builder
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText("$title\n$text"))

            when {
                transfer.failed -> builder.setProgress(0, 0, false)
                transfer.completed -> builder.setProgress(100, 100, false)
                transfer.totalBytes <= 0L -> builder.setProgress(0, 0, true)
                else -> builder.setProgress(100, percent, false)
            }
        } else if (!pcOn) {
            val waitingForTapChoice = NearbyTransferManager.isTapChoicePending()
            val idleText = if (waitingForTapChoice) "Tap to share" else "Receiving on"
            builder
                .setContentTitle("Kineto")
                .setContentText(idleText)
                .setStyle(
                    NotificationCompat.BigTextStyle()
                        .bigText("Kineto\n$idleText")
                )
                .setProgress(0, 0, false)
        } else {
            val pin = TransferQueueRepository.sessionPin.value
            val ip = NetworkMonitor(this).currentStatus().ipAddress
            val https = AppPreferences.useHttps(this) && tlsRelay != null
            val url = ip?.let {
                if (https) "https://$it:$HTTPS_PORT" else "http://$it:$httpPort"
            }
            val title = url ?: "Kineto"
            val text = if (url != null) {
                val fp = if (https) certificateFingerprint else null
                if (fp != null) {
                    "PIN $pin · fingerprint $fp"
                } else {
                    "PIN $pin · open this link on your PC"
                }
            } else {
                "Waiting for a network"
            }
            builder
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText("$title\n$text"))
                .setProgress(0, 0, false)
        }

        // Never show the raw PIN on the lock screen; use a redacted public copy.
        val publicVersion = NotificationCompat.Builder(
            this,
            ReceiverNotifications.Slot.SERVER.channelId
        )
            .setSmallIcon(com.example.kineto.R.drawable.ic_stat_kineto)
            .setColor(0xFFFFFFFF.toInt())
            .setContentTitle("Kineto")
            .setContentText("Open Kineto to see the connection details.")
            .setOngoing(true)
            .setSilent(true)
            .build()
        builder.setPublicVersion(publicVersion)
        return builder.build()
    }

    override fun onDestroy() {
        if (runningInstance === this) runningInstance = null
        try {
            stopServerAction?.invoke()
        } catch (_: Exception) {
        }
        stopServerAction = null
        deferredStop = false
        deferredStopJob?.cancel()
        deferredStopJob = null
        startInProgress = false
        serviceBusy = false
        try {
            tlsRelay?.stop()
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping the HTTPS relay", e)
        }
        tlsRelay = null
        notificationJob?.cancel()
        notificationJob = null
        stopIdleWatch()
        stopObservingNetwork()
        stopPcLinkWatch()
        activeTransfer?.let { transfer ->
            transfer.cancelled = true
            if (transfer.peerReceive) {
                NearbyTransferManager.finishLanReceive(false, "Transfer stopped.")
            }
            finishTransfer(transfer, false)
        }
        activeTransfer = null
        activeWorkCount.set(0)
        releaseLocks()
        ServerAuth.revokeEphemeral()
        LanInbox.noteServerStopped()
        runCatching { VideoTransferCoordinator.cleanup(applicationContext) }
        serviceScope.cancel()
        TransferQueueRepository.setServerRunning(false)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
