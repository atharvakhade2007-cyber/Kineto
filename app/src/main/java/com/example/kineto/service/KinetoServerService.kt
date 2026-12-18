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
import com.example.kineto.repository.TransferQueueRepository
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.origin
import io.ktor.server.request.receiveChannel
import io.ktor.server.request.receiveText
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondOutputStream
import io.ktor.server.response.respondText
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
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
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
        private const val NOTIFICATION_ID = 1001
        private const val CHANNEL_ID = "kineto_server"

        const val ACTION_START = "com.example.kineto.service.action.START"
        const val ACTION_STOP = "com.example.kineto.service.action.STOP"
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
            val app = context.applicationContext
            if (!LanInbox.serverListening) {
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
        val totalBytes: Long
    ) {
        @Volatile
        var bytes = 0L

        @Volatile
        var completed = false

        @Volatile
        var failed = false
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

    /** The port the HTTP server is really bound to. Falls back if 8080 is busy. */
    @Volatile
    private var httpPort: Int = PORT

    @Volatile
    private var lastProgressNotify = 0L

    /** Set when the user opened the PC tab or started the server by hand. */
    @Volatile
    private var pcAllowedManually = false

    private var sslContext: SSLContext? = null
    private var certificateFingerprint: String? = null
    private var keyStore: KeyStore? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        AppPreferences.ensureLoaded(this)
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
                    startForeground(NOTIFICATION_ID, buildNotification())
                    stopForeground(true)
                    stopSelf()
                } else {
                    stopPcServer()
                }
                START_NOT_STICKY
            }
            ACTION_START -> {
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

    private fun startServer() {
        // Enter the foreground immediately so Android does not kill the service.
        startForeground(NOTIFICATION_ID, buildNotification())

        if (stopServerAction != null) return

        failedAttempts.clear()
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
            LanInbox.noteServerStarted(port)
            // mDNS must advertise the real bound port, including after a fallback.
            LanDiscovery.refreshAdvertisement()
            stopServerAction = { httpServer.stop(500, 1500) }

            // Both listeners stay up: the switch only chooses which link the PC
            // should open, so changing it needs no restart.
            if (ensureCertificate()) {
                startHttpsRelay()
            }

            acquireLocks()
            if (pcAllowedManually) TransferQueueRepository.setServerRunning(true)
            startPcLinkWatch()
            Log.d(TAG, "Server started on ${LanInbox.LISTEN_HOST}:$port")
            observePin()
            observeNetwork()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start server", e)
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

    /**
     * Starts TLS in front of the working HTTP server. Ktor 2.3.6 CIO cannot serve
     * HTTPS, so a small relay ends TLS on port 8443 and forwards to 127.0.0.1:8080.
     */
    private fun startHttpsRelay() {
        if (tlsRelay != null) return
        val context = sslContext ?: return
        try {
            val relay = TlsRelay(context, HTTPS_PORT, httpPort)
            relay.start(serviceScope)
            tlsRelay = relay
            Log.d(TAG, "HTTPS relay started on port $HTTPS_PORT")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start the HTTPS relay", e)
        }
    }

    /** Keeps the notification in sync when the PIN is regenerated. */
    private fun observePin() {
        notificationJob?.cancel()
        notificationJob = serviceScope.launch {
            TransferQueueRepository.sessionPin.collect {
                // A new PIN starts a clean slate for every PC.
                failedAttempts.clear()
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
            }

            override fun onLost(network: Network) {
                updateNotification()
            }

            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities
            ) {
                updateNotification()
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
        val usb = UsbLink.isConnected(this)
        val tethering = runCatching {
            NetworkMonitor(this).currentStatus().isUsbTethering
        }.getOrDefault(false)
        return usb || tethering
    }

    /**
     * Holds the CPU and the Wi-Fi radio awake while the server runs, so a PC keeps
     * playing a video after the phone screen turns off.
     */
    private fun acquireLocks() {
        if (wakeLock == null) {
            try {
                val power = getSystemService(Context.POWER_SERVICE) as? PowerManager
                wakeLock = power?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
                    ?.apply {
                        setReferenceCounted(false)
                        acquire(WAKE_LOCK_TIMEOUT_MS)
                    }
            } catch (e: Exception) {
                Log.w(TAG, "Could not take the wake lock", e)
            }
        }
        if (wifiLock == null) {
            try {
                val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE)
                    as? WifiManager
                @Suppress("DEPRECATION")
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wifi?.createWifiLock(mode, WIFI_LOCK_TAG)?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Could not take the Wi-Fi lock", e)
            }
        }
    }

    /** Puts the wake lock back after its safety timeout, if the server still runs. */
    private fun renewWakeLock() {
        val lock = wakeLock ?: return
        try {
            if (!lock.isHeld) lock.acquire(WAKE_LOCK_TIMEOUT_MS)
        } catch (e: Exception) {
            Log.w(TAG, "Could not renew the wake lock", e)
        }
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

    private fun updateNotification() {
        try {
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, buildNotification())
        } catch (e: SecurityException) {
            Log.d(TAG, "Notification permission not granted", e)
        } catch (e: Exception) {
            Log.w(TAG, "Could not update notification", e)
        }
    }

    private fun beginTransfer(transfer: ActiveTransfer) {
        activeTransfer = transfer
        lastProgressNotify = 0L
        updateNotification()
    }

    private fun reportTransferProgress(transfer: ActiveTransfer, bytes: Long) {
        transfer.bytes = bytes
        // Another PC request may have replaced this one in the notification.
        if (activeTransfer !== transfer) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastProgressNotify >= 500L ||
            (transfer.totalBytes > 0L && bytes >= transfer.totalBytes)
        ) {
            lastProgressNotify = now
            updateNotification()
        }
    }

    private fun finishTransfer(transfer: ActiveTransfer, success: Boolean) {
        transfer.completed = success
        transfer.failed = !success
        if (success && transfer.totalBytes > 0L) {
            transfer.bytes = transfer.totalBytes
        }
        if (activeTransfer !== transfer) return
        updateNotification()
        serviceScope.launch {
            delay(3_000L)
            if (activeTransfer === transfer) {
                activeTransfer = null
                updateNotification()
            }
        }
    }

    /**
     * Stops only the PC server. Phone-to-phone receiving keeps the HTTP server up
     * when it is on, so the two toggles stay independent.
     */
    private fun stopPcServer() {
        pcAllowedManually = false
        TransferQueueRepository.setServerRunning(false)
        if (NearbyTransferManager.isAdvertising.value) {
            updateNotification()
        } else {
            stopServer()
        }
    }

    private fun stopServer() {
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
        notificationJob?.cancel()
        notificationJob = null
        stopObservingNetwork()
        stopPcLinkWatch()
        activeTransfer = null
        releaseLocks()
        LanInbox.noteServerStopped()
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

            // One-tap trust for the PC page. The browser keeps a random id in
            // localStorage and sends it as X-Kineto-Client-Id. A trusted id needs no PIN;
            // an unknown id raises a 60-second prompt on the phone and reports "pending".
            get("/api/trust/status") {
                if (!pcBrowserAllowed()) {
                    call.respond(HttpStatusCode.NotFound)
                    return@get
                }
                val clientId = clientIdOf(call)
                val state = if (clientId.isEmpty()) {
                    "unknown"
                } else {
                    LanInbox.pcTrustState(
                        this@KinetoServerService,
                        clientId,
                        clientNameOf(call)
                    )
                }
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respondText(
                    JSONObject().put("state", state).toString(),
                    ContentType.Application.Json
                )
            }

            // The PC asked again after a decline or a timeout.
            post("/api/trust/request") {
                if (!pcBrowserAllowed()) {
                    call.respond(HttpStatusCode.NotFound)
                    return@post
                }
                val clientId = clientIdOf(call)
                val state = if (clientId.isEmpty()) {
                    "unknown"
                } else {
                    LanInbox.requestPcTrust(
                        this@KinetoServerService,
                        clientId,
                        clientNameOf(call)
                    )
                }
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respondText(
                    JSONObject().put("state", state).toString(),
                    ContentType.Application.Json
                )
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
                    it.source == QueuedItem.SOURCE_PC &&
                        it.status != QueuedItem.STATUS_RECEIVED
                }
                call.respondText(
                    jsonFor(pcFiles),
                    ContentType.Application.Json
                )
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

                val declared = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                if (declared != null && declared > ClipboardHandoff.MAX_CHARS) {
                    call.respondText(
                        "That text is too long.",
                        status = HttpStatusCode.PayloadTooLarge
                    )
                    return@post
                }

                val body = call.receiveText()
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
                val body = call.receiveText()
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
                    it.id == id && it.source == QueuedItem.SOURCE_PC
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
                    it.id == id && it.source == QueuedItem.SOURCE_PC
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
                val range = parseRange(rangeHeader, totalSize)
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
                renewWakeLock()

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
                    it.id == id && it.source == QueuedItem.SOURCE_PC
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

                TransferQueueRepository.markStatus(item.id, QueuedItem.STATUS_DOWNLOADING)
                val transfer = ActiveTransfer(
                    name = item.fileName,
                    outgoing = true,
                    totalBytes = item.sizeBytes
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
                    Log.e(TAG, "Failed to stream ${item.fileName}", e)
                }
                finishTransfer(transfer, completed)

                if (completed) {
                    if (AppPreferences.keepAfterDownload(this@KinetoServerService)) {
                        TransferQueueRepository.markStatus(item.id, QueuedItem.STATUS_SENT)
                    } else {
                        TransferQueueRepository.remove(item.id)
                    }
                    Log.d(TAG, "Sent ${item.fileName} (${item.sizeBytes} bytes)")
                } else {
                    // Let the phone retry the same file.
                    TransferQueueRepository.markStatus(item.id, QueuedItem.STATUS_QUEUED)
                }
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
                val totalBytes = call.request.headers[HttpHeaders.ContentLength]
                    ?.toLongOrNull()
                    ?.takeIf { it > 0L }
                    ?: 0L
                val transfer = ActiveTransfer(
                    name = sanitizeFileName(rawName),
                    outgoing = false,
                    totalBytes = totalBytes
                )
                beginTransfer(transfer)
                val saved = try {
                    val channel = call.receiveChannel()
                    saveUpload(rawName) {
                        ProgressInputStream(channel.toInputStream()) { bytes ->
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
                    TransferQueueRepository.enqueue(
                        QueuedItem(
                            fileName = saved.name,
                            mimeType = guessMimeType(saved.name),
                            sizeBytes = saved.sizeBytes,
                            contentUri = saved.uri,
                            status = QueuedItem.STATUS_RECEIVED,
                            bytesTransferred = saved.sizeBytes,
                            source = QueuedItem.SOURCE_PC
                        )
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
                if (!NearbyTransferManager.isAdvertising.value) {
                    call.respondText(
                        "Receiving is off on this phone.",
                        status = HttpStatusCode.Conflict
                    )
                    return@post
                }
                val body = runCatching { JSONObject(call.receiveText()) }.getOrNull()
                val deviceName = body?.optString("deviceName").orEmpty()
                    .ifBlank { "Nearby phone" }
                    .take(40)
                val count = body?.optInt("fileCount", 1)?.coerceIn(1, 500) ?: 1
                val total = body?.optLong("totalBytes", 0L) ?: 0L
                // Persistent id of the sending phone; missing on older builds.
                val senderId = body?.optString("instanceId").orEmpty().trim().take(128)
                val id = UUID.randomUUID().toString()
                LanInbox.clearStale()
                AppPreferences.ensureLoaded(this@KinetoServerService)
                // A valid Kineto NFC tap arms a short trust window, so the receiving
                // session is accepted without a prompt. A device trusted by id skips the
                // prompt automatically. Older clients without an id keep the name rule.
                val trustedDevice = senderId.isNotEmpty() &&
                    AppPreferences.isTrustedDevice(this@KinetoServerService, senderId)
                val legacyTrusted = AppPreferences.nearbyAutoAccept.value &&
                    AppPreferences.isTrustedPeer(this@KinetoServerService, deviceName)
                val accepted = NearbyTransferManager.isTapTrustOpen() ||
                    trustedDevice || legacyTrusted
                if (accepted) {
                    LanInbox.decide(id, true)
                    NearbyTransferManager.beginLanReceive(deviceName, count, total)
                } else {
                    LanInbox.propose(
                        LanInbox.Offer(
                            id = id,
                            deviceName = deviceName,
                            fileCount = count,
                            totalBytes = total,
                            at = System.currentTimeMillis(),
                            deviceId = senderId
                        )
                    )
                    // The prompt closes itself after 60 s; this also settles the offer
                    // when no UI is collecting the prompt state.
                    serviceScope.launch {
                        delay(LanInbox.TRUST_WINDOW_MS + 250L)
                        LanInbox.expireStale()
                    }
                }
                call.respondText(
                    JSONObject().put("id", id).toString(),
                    ContentType.Application.Json
                )
            }

            // Step 2: the sender polls until the answer is in.
            get("/api/peer/offer/{id}") {
                val id = call.parameters["id"].orEmpty()
                val state = when (LanInbox.decision(id)) {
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
                val name = sanitizeFileName(
                    call.request.queryParameters["name"] ?: "received-file"
                )
                AppPreferences.ensureLoaded(this@KinetoServerService)
                val expected = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull() ?: 0L
                NearbyTransferManager.markLanReceiveFlowing(name, expected)
                var received = 0L
                var lastReport = 0L
                val saved = try {
                    val result = NearbyFileStore.save(
                        this@KinetoServerService,
                        name,
                        ProgressInputStream(call.receiveChannel().toInputStream()) { bytes ->
                            received = bytes
                            // One state copy per 100 ms is enough for the HUD; the exact
                            // final value is sent below.
                            val now = SystemClock.elapsedRealtime()
                            if (now - lastReport >= PROGRESS_INTERVAL_MS) {
                                lastReport = now
                                NearbyTransferManager.reportLanReceive(bytes)
                            }
                        },
                        AppPreferences.skipIdenticalFiles.value,
                        expectedSize = expected,
                        treeUri = AppPreferences.saveTree(this@KinetoServerService)
                    )
                    // Send the exact final value, whatever the throttle did above.
                    NearbyTransferManager.reportLanReceive(received)
                    result
                } catch (e: Exception) {
                    Log.w(TAG, "Wi-Fi upload failed", e)
                    null
                }
                val uri = saved?.uri
                if (uri != null) {
                    NearbyTransferManager.showMessage("Received $name over Wi-Fi")
                    TransferQueueRepository.enqueue(
                        QueuedItem(
                            fileName = name,
                            mimeType = NearbyFileStore.mimeFor(name),
                            sizeBytes = saved.sizeBytes,
                            contentUri = uri,
                            status = QueuedItem.STATUS_RECEIVED,
                            bytesTransferred = saved.sizeBytes,
                            source = QueuedItem.SOURCE_PHONE
                        )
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

            // Step 4: close the offer and settle the animation.
            post("/api/peer/done/{id}") {
                val id = call.parameters["id"].orEmpty()
                val accepted = LanInbox.decision(id) == true
                LanInbox.forget(id)
                if (accepted) NearbyTransferManager.finishLanReceive(true, null)
                call.respondText("done")
            }

            // Clear the PC section; phone-to-phone items on the Phone tab stay.
            post("/api/clear") {
                if (!pcBrowserAllowed()) {
                    call.respondText(pcBrowserClosedText(), status = HttpStatusCode.NotFound)
                    return@post
                }
                if (!authorize(call)) return@post
                TransferQueueRepository.clearSource(QueuedItem.SOURCE_PC)
                call.respondText("Queue cleared")
            }
        }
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
        return if (os.isEmpty()) "PC browser" else "$browser on $os"
    }

    /**
     * Validates the PIN, applies escalating lockouts for repeated wrong guesses and
     * writes the error response itself. Returns true when the request may continue.
     */
    private suspend fun authorize(call: ApplicationCall): Boolean {
        val client = try {
            call.request.origin.remoteHost
        } catch (e: Exception) {
            "unknown"
        }
        // Only a PIN that was actually sent counts as an attempt. A pasted PIN may carry
        // a space, so the value is trimmed before the comparison.
        val rawPin = call.request.queryParameters["pin"] ?: call.request.headers["X-Pin"]
        val pin = rawPin?.trim()
        val expected = TransferQueueRepository.sessionPin.value
        if (!pin.isNullOrEmpty() && pin == expected) {
            val state = failedAttempts.getOrPut(client) { AttemptState() }
            synchronized(state) {
                state.failures = 0
                state.blockedUntil = 0L
            }
            return true
        }

        // A device the user already trusted (or allowed for this session) needs no PIN.
        val clientId = clientIdOf(call)
        if (clientId.isNotEmpty() &&
            LanInbox.isClientTrusted(this@KinetoServerService, clientId)
        ) {
            val state = failedAttempts.getOrPut(client) { AttemptState() }
            synchronized(state) {
                state.failures = 0
                state.blockedUntil = 0L
            }
            return true
        }

        val now = System.currentTimeMillis()
        val state = failedAttempts.getOrPut(client) { AttemptState() }

        // A correct PIN always works, even during a lockout. The lockout only slows
        // guessing; it must never lock the owner out of their own phone.
        if (pin.isNullOrEmpty()) {
            // No PIN was sent, so this is not a guess. Answer without counting it, or a
            // stray request could lock the PC out before the user types anything.
            call.respond(HttpStatusCode.Unauthorized)
            return false
        }

        val blockedFor = synchronized(state) {
            if (state.blockedUntil > now) state.blockedUntil - now else 0L
        }
        if (blockedFor > 0) {
            val seconds = (blockedFor / 1000 + 1).toInt()
            call.response.header(HttpHeaders.RetryAfter, seconds.toString())
            call.respondText(
                "Too many wrong PIN attempts. Try again in $seconds s.",
                status = HttpStatusCode.TooManyRequests
            )
            return false
        }

        synchronized(state) {
            state.failures++
            if (state.failures >= MAX_FAILED_ATTEMPTS) {
                val over = state.failures - MAX_FAILED_ATTEMPTS
                val lockout = (BASE_LOCKOUT_MS * (1L shl over.coerceIn(0, 4)))
                    .coerceAtMost(MAX_LOCKOUT_MS)
                state.blockedUntil = now + lockout
            }
        }
        // Keep the table small: drop clients that are not locked and have no strikes.
        if (failedAttempts.size > 128) {
            failedAttempts.keys
                .filter { key ->
                    key != client && failedAttempts[key]?.let {
                        it.failures == 0 && it.blockedUntil <= now
                    } == true
                }
                .forEach { key -> failedAttempts.remove(key) }
        }
        call.respond(HttpStatusCode.Unauthorized)
        return false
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
        canvas.drawColor(0xFF0A1128.toInt())

        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        paint.color = 0xFF2563EB.toInt()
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

    private fun humanSize(bytes: Long): String = when {
        bytes <= 0L -> "0 B"
        bytes >= 1_000_000_000L -> "%.1f GB".format(bytes / 1_000_000_000.0)
        bytes >= 1_000_000L -> "%.1f MB".format(bytes / 1_000_000.0)
        bytes >= 1_000L -> "%.0f KB".format(bytes / 1_000.0)
        else -> "$bytes B"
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
                "\"status\":\"${escape(item.status)}\"" +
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

    /**
     * Reads a "bytes=start-end" header. Returns null when there is no usable range,
     * which the caller answers with 200 or 416.
     */
    private fun parseRange(header: String?, totalSize: Long): Pair<Long, Long>? {
        if (header.isNullOrBlank()) return null
        val value = header.trim()
        if (!value.startsWith("bytes=", ignoreCase = true)) return null
        val spec = value.substring(6).substringBefore(',').trim()
        val dash = spec.indexOf('-')
        if (dash < 0) return null
        val startText = spec.substring(0, dash).trim()
        val endText = spec.substring(dash + 1).trim()

        if (startText.isEmpty()) {
            // "bytes=-500" means the last 500 bytes.
            val suffix = endText.toLongOrNull() ?: return null
            if (suffix <= 0L) return null
            val start = (totalSize - suffix).coerceAtLeast(0L)
            return start to (totalSize - 1L)
        }

        val start = startText.toLongOrNull() ?: return null
        if (start < 0L || start >= totalSize) return null
        val end = if (endText.isEmpty()) totalSize - 1L else endText.toLongOrNull() ?: return null
        if (end < start) return null
        return start to end.coerceAtMost(totalSize - 1L)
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
    private fun saveUpload(rawName: String, open: () -> InputStream): SavedUpload? {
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
                val written = try {
                    contentResolver.openOutputStream(target)?.use { output ->
                        open().use { input -> input.copyTo(output, BUFFER_SIZE) }
                    } != null
                } catch (e: Exception) {
                    Log.e(TAG, "Could not write $name", e)
                    false
                }
                if (!written) {
                    contentResolver.delete(target, null, null)
                    return null
                }
                contentResolver.update(
                    target,
                    ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                    null,
                    null
                )
                SavedUpload(displayName, target, fileSize(target, 0L))
            } else {
                val baseDir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: filesDir
                val dir = if (AppPreferences.autoOrganizeFiles(this)) {
                    File(baseDir, NearbyFileStore.resolveReceiveSubfolder(name, mime))
                } else {
                    baseDir
                }
                dir.mkdirs()
                val target = uniqueFile(dir, name)
                target.outputStream().use { output ->
                    open().use { input -> input.copyTo(output, BUFFER_SIZE) }
                }
                SavedUpload(target.name, Uri.fromFile(target), target.length())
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
        private val onBytes: (Long) -> Unit
    ) : FilterInputStream(input) {
        private var total = 0L

        override fun read(): Int {
            val byte = super.read()
            if (byte >= 0) {
                total++
                onBytes(total)
            }
            return byte
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val read = super.read(buffer, offset, length)
            if (read > 0) {
                total += read
                onBytes(total)
            }
            return read
        }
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
            keyStore = store
            sslContext = createSslContext(store)
            certificateFingerprint = fingerprintFor(store, CERT_ALIAS)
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
        val digest = MessageDigest.getInstance(FINGERPRINT_ALGORITHM)
        val bytes = certificate.encoded
        val hash = digest.digest(bytes)
        val hex = hash.joinToString(":") { String.format("%02X", it) }
        return hex
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Kineto Server",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows the file sharing server address and PIN"
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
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

        val pcOn = TransferQueueRepository.serverRunning.value
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(com.example.kineto.R.drawable.ic_stat_kineto)
            .setColor(0xFF172854.toInt())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openApp)
        if (pcOn) {
            builder.addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Stop server",
                stopIntent
            )
        }

        val transfer = activeTransfer
        if (transfer != null) {
            val percent = if (transfer.totalBytes > 0L) {
                ((transfer.bytes * 100L) / transfer.totalBytes).toInt().coerceIn(0, 100)
            } else {
                0
            }
            val title = when {
                transfer.failed -> "Transfer failed"
                transfer.completed ->
                    if (transfer.outgoing) "File sent to PC" else "File received from PC"

                transfer.outgoing -> "Sending to PC"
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

                transfer.totalBytes > 0L ->
                    "${transfer.name} · $percent% · " +
                        "${humanSize(transfer.bytes)} of ${humanSize(transfer.totalBytes)}"

                else -> "${transfer.name} · ${humanSize(transfer.bytes)}"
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
            builder
                .setContentTitle("Kineto receiver")
                .setContentText("Phone-to-phone receiving is on")
                .setStyle(
                    NotificationCompat.BigTextStyle()
                        .bigText("Kineto receiver\nPhone-to-phone receiving is on")
                )
                .setProgress(0, 0, false)
        } else {
            val pin = TransferQueueRepository.sessionPin.value
            val ip = NetworkMonitor(this).currentStatus().ipAddress
            val https = AppPreferences.useHttps(this) && tlsRelay != null
            val url = ip?.let {
                if (https) "https://$it:$HTTPS_PORT" else "http://$it:$httpPort"
            }
            val title = url ?: "Kineto is waiting for a network"
            val text = if (url != null) {
                val fp = if (https) certificateFingerprint else null
                if (fp != null) {
                    "PIN $pin  •  open this link on your PC  •  fingerprint $fp"
                } else {
                    "PIN $pin  •  open this link on your PC"
                }
            } else {
                "Connect to Wi-Fi or USB tethering"
            }
            builder
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText("$title\n$text"))
                .setProgress(0, 0, false)
        }

        return builder.build()
    }

    override fun onDestroy() {
        try {
            stopServerAction?.invoke()
        } catch (_: Exception) {
        }
        stopServerAction = null
        notificationJob?.cancel()
        notificationJob = null
        stopObservingNetwork()
        stopPcLinkWatch()
        activeTransfer = null
        releaseLocks()
        LanInbox.noteServerStopped()
        serviceScope.cancel()
        TransferQueueRepository.setServerRunning(false)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
