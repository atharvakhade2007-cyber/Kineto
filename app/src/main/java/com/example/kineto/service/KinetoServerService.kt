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
import android.content.pm.PackageManager
import android.content.res.AssetFileDescriptor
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
import com.example.kineto.transfer.DuplicateChoice
import com.example.kineto.transfer.DuplicateNaming
import com.example.kineto.transfer.PreviewChunkCache
import com.example.kineto.transfer.TransferFormat
import com.example.kineto.transfer.TransferPhase
import com.example.kineto.transfer.TransferRanges
import com.example.kineto.transfer.TransferRateWindow
import com.example.kineto.transfer.TransferRegistry
import com.example.kineto.transfer.UploadPartMeta
import com.example.kineto.transfer.UploadParts
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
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
import io.ktor.utils.io.ByteReadChannel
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
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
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
        internal const val TAG = "KinetoServerService"

        const val PORT = 8080

        const val ACTION_START = "com.example.kineto.service.action.START"
        const val ACTION_STOP = "com.example.kineto.service.action.STOP"
        const val ACTION_STOP_TRANSFER = "com.example.kineto.service.action.STOP_TRANSFER"
        const val EXTRA_TRANSFER_KEY = "com.example.kineto.service.extra.TRANSFER_KEY"
        const val ACTION_TURN_OFF_RECEIVING = "com.example.kineto.service.action.TURN_OFF_RECEIVING"
        const val EXTRA_ALLOW_PC = "com.example.kineto.service.extra.ALLOW_PC"
        internal const val ACTION_TETHER_STATE_CHANGED = "android.net.conn.TETHER_STATE_CHANGED"

        internal const val ASSET_INDEX_HTML = "index.html"
        internal const val ASSET_APP_CSS = "app.css"
        internal val ASSET_APP_SCRIPTS = listOf(
            "app-core.js",
            "app-gate.js",
            "app-files.js",
            "app-player.js",
            "app-clipboard.js",
            "app-scratchpad.js",
            "app-transfers.js",
            "app-ui.js"
        )

        internal const val MANIFEST_JSON =
            "{\"name\":\"Kineto\",\"short_name\":\"Kineto\"," +
                "\"start_url\":\"/\",\"scope\":\"/\",\"display\":\"standalone\"," +
                "\"background_color\":\"#090c10\",\"theme_color\":\"#0284c7\"," +
                "\"icons\":[{\"src\":\"/apple-touch-icon.png\",\"sizes\":\"180x180\"," +
                "\"type\":\"image/png\",\"purpose\":\"any\"}]}"
        /** Bounded stop-and-copy buffer for uploads and downloads (128 KB). */
        internal const val BUFFER_SIZE = 128 * 1024

        /** Small chunks keep the first frame of a video quick to arrive. */
        internal const val STREAM_BUFFER_SIZE = 64 * 1024

        /** Fail an upload that sends no data for this long. */
        internal const val UPLOAD_STALL_TIMEOUT_MS = 60_000L
        const val HTTPS_PORT = 8443

        /** Held while the server runs, so playback survives a screen-off phone. */
        internal const val WAKE_LOCK_TAG = "Kineto:ServerWakeLock"
        internal const val WIFI_LOCK_TAG = "Kineto:WifiLock"
        internal const val WAKE_LOCK_TIMEOUT_MS = 2L * 60 * 60 * 1000
        internal const val CERT_ALIAS = "kineto_local"
        internal const val KEY_FILE = "kineto_key.p12"
        // Only used to open key files made by older versions. Those files are saved again
        // with the per-install password from AppPreferences.keystorePassword().
        internal const val LEGACY_KEY_PASSWORD = "kineto_local_key"
        internal const val FINGERPRINT_ALGORITHM = "SHA-256"

        /** How often the receive animation may be updated while bytes flow. */
        internal const val PROGRESS_INTERVAL_MS = 100L
        internal const val MAX_UPLOAD_NAME_RETRIES = 20
        internal const val MAX_FAILED_ATTEMPTS = 5
        internal const val BASE_LOCKOUT_MS = 30_000L
        internal const val MAX_LOCKOUT_MS = 5 * 60_000L
        internal const val MAX_UPLOAD_BYTES = 16L * 1024 * 1024 * 1024
        internal const val MIN_FREE_AFTER_UPLOAD_BYTES = 64L * 1024 * 1024
        internal const val IDLE_CHECK_INTERVAL_MS = 30_000L
        internal const val STOP_GRACE_MS = 20_000L
        internal const val POST_OFFER_GRACE_MS = 30_000L

        @Volatile
        internal var startInProgress = false

        @Volatile
        internal var serviceBusy = false

        /** True while this instance has called startForeground for the fixed ID. */
        @Volatile
        internal var foregroundActive = false

        @Volatile
        internal var runningInstance: KinetoServerService? = null

        /** Hard stop for a single PC upload/download or phone-to-phone receive route. */
        internal const val PEER_RECEIVE_MAX_MS = 31 * 60_000L

        /** Asks the running service to cancel its active upload or download. */
        fun cancelActiveTransfer(context: Context) {
            val app = context.applicationContext
            if (!LanInbox.serverListening) return
            val intent = Intent(app, KinetoServerService::class.java)
                .setAction(ACTION_STOP_TRANSFER)
            runCatching { app.startService(intent) }
                .onFailure { Log.w(TAG, "Could not cancel the active transfer") }
        }

        /** Cancels only the transfer identified by its notification/queue/stream key. */
        fun cancelTransfer(context: Context, key: String) {
            val app = context.applicationContext
            if (!LanInbox.serverListening || key.isBlank()) return
            val intent = Intent(app, KinetoServerService::class.java)
                .setAction(ACTION_STOP_TRANSFER)
                .putExtra(EXTRA_TRANSFER_KEY, key)
            runCatching { app.startService(intent) }
                .onFailure { Log.w(TAG, "Could not cancel the transfer") }
        }

        /** True while the running server has a transfer or a keep-alive window. */
        fun hasActiveWork(): Boolean =
            runningInstance?.let { it.isBusyNow() || !it.activeTransfers.isEmpty() } ?: false

        /** True while the server owns an incoming transfer (PC upload or phone send). */
        fun isReceivingTransfer(): Boolean =
            runningInstance?.activeTransfers?.snapshot()?.any { !it.outgoing } == true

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
            // Auto-start paths (tile, USB receiver, wired link) have no dialog to ask for
            // POST_NOTIFICATIONS, so remember the missing permission for the in-app banner.
            NotificationPermissionGate.noteServerStart(app)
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

        // Distinct from SERVER_ALERT_NOTIFICATION_ID (1002), so the USB prompt can
        // never overwrite or be overwritten by a transfer alert.
        internal const val USB_PROMPT_NOTIFICATION_ID = 1004
        internal const val CHANNEL_USB_ID = "kineto_usb_tether"

        @Volatile
        internal var usbPromptShown = false

        /** Creates the silent USB channel before any prompt is posted. */
        internal fun ensureUsbTetherChannel(app: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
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
            val manager = app.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return
            manager.createNotificationChannel(channel)
        }

        /** Shows one notification that asks the user to enable USB tethering. */
        fun notifyUsbTetherPrompt(context: Context, force: Boolean = false) {
            val app = context.applicationContext
            ensureUsbTetherChannel(app)
            val notifications = NotificationManagerCompat.from(app)
            if (!notifications.areNotificationsEnabled()) {
                return
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(
                    app,
                    android.Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                return
            }
            if (usbPromptShown && !force) return
            val openApp = PendingIntent.getActivity(
                app,
                6,
                Intent(app, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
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
                .setContentIntent(openApp)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .addAction(android.R.drawable.ic_menu_manage, "Tethering settings", openTethering)
                .addAction(android.R.drawable.stat_notify_sync, "Retry wired server", retry)
                .build()
            try {
                notifications.notify(USB_PROMPT_NOTIFICATION_ID, notification)
                usbPromptShown = true
            } catch (e: SecurityException) {
                Log.w(TAG, "No notification permission for the USB prompt", e)
            } catch (e: Exception) {
                Log.w(TAG, "Could not post the USB prompt", e)
            }
        }

        /** Removes the USB tethering prompt. */
        fun clearUsbTetherPrompt(context: Context) {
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

    internal class AttemptState {
        var failures = 0
        var blockedUntil = 0L
    }

    /** Wrong-PIN throttling, keyed by client address. */
    internal val failedAttempts = ConcurrentHashMap<String, AttemptState>()

    internal class ActiveTransfer(
        val name: String,
        val outgoing: Boolean,
        val totalBytes: Long,
        val queueItemId: String? = null,
        val peerReceive: Boolean = false,
        val notificationKey: String = "",
        val senderName: String = "",
        val streamId: String? = null,
        val previewOnly: Boolean = false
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

        /** RECEIVING, SAVING or COMMITTING; never inferred from byte progress. */
        @Volatile
        var phase: String = TransferPhase.RECEIVING

        /** Short reason shown by the alert notification and /api/files on failure. */
        @Volatile
        var error: String? = null

        /** True when a duplicate destination was intentionally skipped by the user. */
        @Volatile
        var skipped = false

        val rate = TransferRateWindow()

        @Volatile
        var lastQueuePush = 0L
    }

    /** A file uploaded from the PC and saved on the phone, ready to show in the PC list. */
    internal data class SavedUpload(
        val name: String,
        val uri: Uri,
        val sizeBytes: Long,
        val skipped: Boolean = false
    )

    /** Home-screen icon, drawn once on the phone so the page needs no image file. */
    internal val iconPng: ByteArray by lazy { buildIconPng() }

    internal var stopServerAction: (() -> Unit)? = null
    internal val receivingStopGuard = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile
    internal var tlsRelay: TlsRelay? = null
    internal var indexHtml: String = "<h1>Kineto</h1><p>Web UI not available.</p>"
    internal val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal var notificationJob: Job? = null
    internal var networkCallback: ConnectivityManager.NetworkCallback? = null
    internal var connectivityManager: ConnectivityManager? = null
    internal var wakeLock: PowerManager.WakeLock? = null
    internal var wifiLock: WifiManager.WifiLock? = null
    internal var usbReceiver: BroadcastReceiver? = null
    internal var pcLinkWasActive = false

    /** Keyed transfer registry: concurrent transfers never overwrite each other. */
    internal val activeTransfers = TransferRegistry<ActiveTransfer>()

    /** The transfer currently shown by the alert notification. */
    @Volatile
    internal var alertTransfer: ActiveTransfer? = null

    internal val activeTransferLock = Any()

    internal val transferSeq = java.util.concurrent.atomic.AtomicLong(0L)

    internal val activeWorkCount = java.util.concurrent.atomic.AtomicInteger(0)

    @Volatile
    internal var keepAliveUntil = 0L

    @Volatile
    internal var deferredStop = false
    internal var deferredStopJob: Job? = null

    @Volatile
    internal var lastLockRenewAt = 0L

    /** The port the HTTP server is really bound to. Falls back if 8080 is busy. */
    @Volatile
    internal var httpPort: Int = PORT

    /** Address signature the current server binding and TLS certificate were made for. */
    @Volatile
    internal var boundAddressSignature: String = ""

    @Volatile
    internal var lastProgressNotify = 0L

    /** Last integer percent shown on the transfer alert, to skip unchanged progress. */
    @Volatile
    internal var lastProgressPercent = -1

    /** Elapsed time of the last authorized PC request; drives the idle auto-stop. */
    @Volatile
    internal var lastActivityMs = 0L

    internal var idleJob: Job? = null

    /** Set when the user opened the PC tab or started the server by hand. */
    @Volatile
    internal var pcAllowedManually = false

    internal var sslContext: SSLContext? = null
    internal var certificateFingerprint: String? = null
    internal var keyStore: KeyStore? = null

    override fun onCreate() {
        super.onCreate()
        runningInstance = this
        ReceiverNotifications.ensureChannel(this, ReceiverNotifications.Slot.SERVER)
        ReceiverNotifications.ensureChannel(this, ReceiverNotifications.Slot.SERVER_ALERT)
        AppPreferences.ensureLoaded(this)
        // Wipe Incognito leftovers before the queue or history loads from disk.
        PrivacyControls.ensureIncognitoCleanup(this)
        ServerAuth.pruneStored(this)
        TransferQueueRepository.init(this)
        sweepOrphanUploadParts()
        indexHtml = loadAsset(ASSET_INDEX_HTML)
            ?: "<h1>Kineto</h1><p>Web UI not available.</p>"
    }

    /**
     * Removes `.part` / `.meta` pairs in upload_parts that no live queue row owns, plus
     * sidecars whose metadata does not validate against the part on disk.
     */
    internal fun sweepOrphanUploadParts() {
        val partDir = File(filesDir, "upload_parts")
        val activeIds = TransferQueueRepository.queue.value
            .filter { item -> item.status !in setOf(
                QueuedItem.STATUS_COMPLETED,
                QueuedItem.STATUS_SENT,
                QueuedItem.STATUS_RECEIVED
            ) }
            .filter { item ->
                item.partialPath?.startsWith(partDir.absolutePath) == true ||
                    item.id.startsWith("upload-")
            }
            .map { it.id }
            .toSet()
        UploadParts.sweepOrphans(partDir, activeIds, retentionMs = 0L)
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
                    foregroundActive = false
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
                    val target = intent.getStringExtra(EXTRA_TRANSFER_KEY).orEmpty()
                    // A keyed cancel targets only that transfer. Never fall back to
                    // cancelling every active transfer when the key is already gone.
                    if (target.isBlank()) {
                        cancelActiveTransfer()
                    } else {
                        cancelTransferById(target)
                    }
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

    /**
     * Enters the foreground once with the fixed ID. Later server starts update the same
     * entry in place, so the shade card never disappears and re-pops.
     */
    internal fun enterForeground() {
        if (!foregroundActive) {
            startForeground(ReceiverNotifications.SERVER_NOTIFICATION_ID, buildNotification())
            foregroundActive = true
        } else {
            updateNotification()
        }
        ReceiverNotifications.noteForeground(ReceiverNotifications.Slot.SERVER, notificationKey())
    }

    internal fun startServer() {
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
            observePin()
            observeNetwork()
            startIdleWatch()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start server", e)
            startInProgress = false
            LanInbox.noteServerStopped()
            TransferQueueRepository.setServerRunning(false)
            foregroundActive = false
            stopForeground(true)
            stopSelf()
        }
    }

    /** Returns 8080 when free, else the next free port up to 8089. */
    internal fun chooseHttpPort(): Int {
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
    internal fun networkSignature(): String {
        val status = runCatching { NetworkMonitor(this).currentStatus() }.getOrNull()
        val addresses = localAddresses().sorted().joinToString(",")
        return "${status?.ipAddress.orEmpty()}|${status?.interfaceName.orEmpty()}|" +
            "${status?.isUsbTethering}|$addresses"
    }

    /**
     * Re-checks the LAN/USB address. When it changed and no work is active, Ktor is
     * stopped and bound again so TLS and the notification carry the new address.
     */
    internal fun rebindIfNetworkChanged(): Boolean {
        if (stopServerAction == null) return false
        val signature = networkSignature()
        if (signature == boundAddressSignature) {
            updateNotification()
            return false
        }
        if (isBusyNow() || !activeTransfers.isEmpty()) {
            updateNotification()
            return false
        }
        // Re-check under the lifecycle lock so a transfer cannot start halfway through
        // a rebind and get silently dropped.
        val canRebind = synchronized(activeTransferLock) {
            activeTransfers.isEmpty() && !isBusyNow()
        }
        if (!canRebind) {
            updateNotification()
            return false
        }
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
    internal fun startHttpsRelay(): Boolean {
        if (tlsRelay != null) return true
        val context = sslContext ?: return false
        return try {
            val relay = TlsRelay(context, HTTPS_PORT, httpPort)
            relay.start(serviceScope)
            tlsRelay = relay
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start the HTTPS relay", e)
            false
        }
    }

    /** Keeps the notification in sync when the PIN is regenerated. */
    internal fun observePin() {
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
    internal fun observeNetwork() {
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

    internal fun refreshTileSubtitles() {
        com.example.kineto.discovery.ServerTileService.requestRefresh(applicationContext)
        com.example.kineto.discovery.VisibilityTileService.requestRefresh(applicationContext)
    }

    internal fun stopObservingNetwork() {
        val callback = networkCallback ?: return
        try {
            connectivityManager?.unregisterNetworkCallback(callback)
        } catch (e: Exception) {
            Log.w(TAG, "Could not stop watching the network", e)
        }
        networkCallback = null
        connectivityManager = null
    }

    /**
     * Stops the PC server after the configured idle window when no file transfer is
     * running and no browser request arrived. Only a manually started PC server is
     * stopped; phone-to-phone receiving keeps its own lifecycle.
     */
    internal fun startIdleWatch() {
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
                    stopPcServer()
                    break
                }
            }
        }
    }

    internal fun stopIdleWatch() {
        idleJob?.cancel()
        idleJob = null
    }

    /**
     * Stops the server when the PC link goes away, even after the app screen is closed.
     * Only a real connected-to-disconnected change stops it, so a manual start on a
     * charger or on Wi-Fi is left alone.
     */
    internal fun startPcLinkWatch() {
        if (usbReceiver != null) return
        pcLinkWasActive = isPcLinkActive()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val active = isPcLinkActive()
                val was = pcLinkWasActive
                pcLinkWasActive = active
                if (was && !active) {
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

    internal fun stopPcLinkWatch() {
        val receiver = usbReceiver ?: return
        try {
            unregisterReceiver(receiver)
        } catch (e: Exception) {
            Log.w(TAG, "Could not stop watching the PC link", e)
        }
        usbReceiver = null
    }

    internal fun isPcLinkActive(): Boolean {
        return UsbLink.isUsbTethering(this)
    }

    /**
     * Holds the CPU and the Wi-Fi radio awake while the server runs, so a PC keeps
     * playing a video after the phone screen turns off.
     */
    internal fun acquireLocks() {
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
    internal fun renewWakeLock() {
        acquireLocks()
    }

    /** Gives the battery back as soon as the server stops. */
    internal fun releaseLocks() {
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
    internal fun forceResyncNotification() {
        ReceiverNotifications.resync(
            this,
            ReceiverNotifications.Slot.SERVER,
            notificationKey()
        ) { buildNotification() }
        alertTransfer?.let { transfer ->
            ReceiverNotifications.resync(
                this,
                ReceiverNotifications.Slot.SERVER_ALERT,
                transferNotificationKey(transfer)
            ) { buildTransferNotification(transfer) }
        }
    }

    /** Stable content key so retries and duplicate callbacks cannot post the same state. */
    internal fun notificationKey(): String {
        val pc = TransferQueueRepository.serverRunning.value
        val pin = if (pc) TransferQueueRepository.sessionPin.value else ""
        val https = AppPreferences.useHttpsFor(this) && tlsRelay != null
        val status = if (pc) runCatching { NetworkMonitor(this).currentStatus() }.getOrNull() else null
        val url = if (pc) {
            "${status?.ipAddress.orEmpty()}|${status?.isUsbTethering}|$https|" +
                "${certificateFingerprint.orEmpty()}|${if (https) HTTPS_PORT else httpPort}"
        } else {
            ""
        }
        return "$pc|$pin|$url"
    }

    internal fun updateNotification() {
        ReceiverNotifications.post(
            this,
            ReceiverNotifications.Slot.SERVER,
            notificationKey()
        ) { buildNotification() }
    }

    /** Dedupe key carries phase, speed, ETA and error so each visible change posts once. */
    internal fun transferNotificationKey(transfer: ActiveTransfer): String =
        "${transfer.notificationKey}|${transfer.name}|${transfer.phase}|${transfer.bytes}|" +
            "${transfer.totalBytes}|${transfer.speedBps}|${transfer.etaSeconds}|" +
            "${transfer.completed}|${transfer.failed}|${transfer.error.orEmpty()}"

    internal fun updateTransferAlert(transfer: ActiveTransfer) {
        // Updates the same fixed alert ID in place. The content key only drops an
        // identical repeat, so progress ticks never cancel or re-create the entry.
        ReceiverNotifications.post(
            this,
            ReceiverNotifications.Slot.SERVER_ALERT,
            transferNotificationKey(transfer)
        ) { buildTransferNotification(transfer) }
    }

    internal fun isBusyNow(): Boolean =
        activeWorkCount.get() > 0 ||
            SystemClock.elapsedRealtime() < keepAliveUntil ||
            LanInbox.hasActiveOffers()

    internal fun keepAlive(ms: Long = STOP_GRACE_MS) {
        val until = SystemClock.elapsedRealtime() + ms
        if (until > keepAliveUntil) keepAliveUntil = until
        serviceBusy = isBusyNow()
        renewWakeLock()
    }

    internal fun beginWork() {
        activeWorkCount.incrementAndGet()
        lastLockRenewAt = SystemClock.elapsedRealtime()
        keepAlive()
    }

    internal fun endWork() {
        if (activeWorkCount.decrementAndGet() < 0) activeWorkCount.set(0)
        keepAlive()
        serviceBusy = isBusyNow()
        if (deferredStop) ensureDeferredStopWatch()
    }

    internal fun ensureDeferredStopWatch() {
        if (!deferredStop || deferredStopJob?.isActive == true) return
        deferredStopJob = serviceScope.launch {
            while (isActive && deferredStop) {
                delay(1_000L)
                maybeRunDeferredStop()
            }
        }
    }

    internal fun maybeRunDeferredStop() {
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

    internal fun beginTransfer(transfer: ActiveTransfer) {
        synchronized(activeTransferLock) {
            activeTransfers.register(transfer.notificationKey, transfer)
            if (alertTransfer == null) alertTransfer = transfer
        }
        transfer.rate.reset()
        lastProgressNotify = 0L
        lastProgressPercent = -1
        ReceiverNotifications.beginTransfer(
            ReceiverNotifications.Slot.SERVER_ALERT,
            transfer.notificationKey
        )
        beginWork()
        updateTransferAlert(alertTransfer ?: transfer)
        updateNotification()
    }

    internal fun reportTransferProgress(transfer: ActiveTransfer, bytes: Long) {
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
        val percent = if (transfer.totalBytes > 0L) {
            ((bytes * 100L) / transfer.totalBytes).toInt().coerceIn(0, 100)
        } else {
            0
        }
        // Android sheds notify() calls above 5 per second on the same ID. Progress
        // updates run at most once per second (or on a percent step after 750 ms),
        // so the alert is never dropped. Terminal states do not use this path.
        val elapsed = now - lastProgressNotify
        val percentChanged = percent != lastProgressPercent
        val progressDue =
            (percentChanged && elapsed >= 750L) || elapsed >= 1000L || complete
        if (alertTransfer === transfer && progressDue) {
            lastProgressNotify = now
            lastProgressPercent = percent
            updateTransferAlert(transfer)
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

    /** Moves a transfer into SAVING/COMMITTING and refreshes the alert/queue phase. */
    internal fun markTransferPhase(transfer: ActiveTransfer, phase: String) {
        transfer.phase = phase
        updateTransferAlert(transfer)
        val queueId = transfer.queueItemId ?: return
        TransferQueueRepository.markStatus(queueId, phase)
    }

    internal fun finishTransfer(transfer: ActiveTransfer, success: Boolean) {
        // A retry, a finally block or a second callback must not finish twice or post
        // a second terminal notification for the same transfer.
        if (!transfer.finished.compareAndSet(false, true)) return
        val ok = success && !transfer.cancelled
        transfer.completed = ok
        transfer.failed = !ok
        if (!ok) {
            transfer.error = transfer.error?.takeIf { it.isNotBlank() }
                ?: if (transfer.cancelled) "Stopped" else "Transfer failed"
        }
        transfer.rate.reset()
        if (ok && transfer.totalBytes > 0L) transfer.bytes = transfer.totalBytes
        if (ok) {
            transfer.speedBps = 0L
            transfer.etaSeconds = 0L
        }
        endWork()
        val wasRegistered = activeTransfers.remove(transfer.notificationKey, transfer)
        val wasAlert = alertTransfer === transfer
        if (wasAlert) alertTransfer = null
        ReceiverNotifications.postTerminalOnce(
            this,
            ReceiverNotifications.Slot.SERVER_ALERT,
            transfer.notificationKey,
            "terminal:${transfer.notificationKey}:${if (ok) "ok" else "failed"}"
        ) { buildTransferNotification(transfer) }
        if (wasRegistered && wasAlert) {
            val next = activeTransfers.snapshot().lastOrNull()
            if (next != null) {
                alertTransfer = next
                updateTransferAlert(next)
            }
        }
        if (deferredStop) ensureDeferredStopWatch()
    }

    internal fun cancelTransfer(transfer: ActiveTransfer, note: String = "Transfer stopped.") {
        if (transfer.finished.get()) return
        transfer.cancelled = true
        transfer.error = note
        if (transfer.peerReceive) {
            NearbyTransferManager.finishLanReceive(false, note)
        }
        finishTransfer(transfer, false)
    }

    internal fun cancelActiveTransfer() {
        val transfers = activeTransfers.snapshot()
        if (transfers.isEmpty()) return
        transfers.forEach { cancelTransfer(it) }
        if (!TransferQueueRepository.serverRunning.value &&
            !NearbyTransferManager.isAdvertising.value
        ) {
            deferredStop = true
            ensureDeferredStopWatch()
        }
    }

    /**
     * Cancels only the transfers matching a queue item id, stream id or transfer key.
     * Parallel range connections for the same item are all stopped; unrelated
     * transfers and preview streams keep running.
     */
    internal fun cancelTransferById(target: String): Boolean {
        if (target.isBlank()) return false
        val matches = activeTransfers.snapshot().filter {
            it.notificationKey == target || it.queueItemId == target || it.streamId == target
        }
        if (matches.isEmpty()) return false
        matches.forEach { cancelTransfer(it) }
        if (!TransferQueueRepository.serverRunning.value &&
            !NearbyTransferManager.isAdvertising.value
        ) {
            deferredStop = true
            ensureDeferredStopWatch()
        }
        return true
    }

    /** Fails every live transfer and posts each terminal state before tearing down. */
    internal fun failActiveTransfer(note: String) {
        activeTransfers.snapshot().forEach { cancelTransfer(it, note) }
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
    internal fun stopReceivingSafely() {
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
    internal fun stopPcServer() {
        clearUsbTetherPrompt(this)
        pcAllowedManually = false
        TransferQueueRepository.setServerRunning(false)
        if (NearbyTransferManager.isAdvertising.value) {
            updateNotification()
        } else {
            stopServer()
        }
    }

    internal fun stopServer(force: Boolean = false) {
        if (!force && isBusyNow()) {
            deferredStop = true
            serviceBusy = true
            ensureDeferredStopWatch()
            return
        }
        // Give every live transfer an explicit terminal state before the socket disappears.
        activeTransfers.snapshot().forEach { transfer ->
            cancelTransfer(transfer)
        }
        activeTransfers.clear()
        alertTransfer = null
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
        sweepOrphanUploadParts()
        DuplicateResolutionCoordinator.clear()
        releaseLocks()
        LanInbox.noteServerStopped()
        ServerAuth.revokeEphemeral()
        ClipboardHandoff.clear()
        TransferQueueRepository.setServerRunning(false)
        // Removes only the foreground ID (1001); a terminal alert on 1002 stays visible.
        foregroundActive = false
        stopForeground(true)
        stopSelf()
    }


    internal fun Application.configureRoutes() {
        routing {
            this@KinetoServerService.registerWebRoutes(this)
            this@KinetoServerService.registerFilesRoutes(this)
            this@KinetoServerService.registerStreamRoutes(this)
            this@KinetoServerService.registerUploadRoutes(this)
            this@KinetoServerService.registerPeerRoutes(this)
            this@KinetoServerService.registerQueueRoutes(this)
        }
    }

    /**
     * The Kineto logo, drawn once on the phone so the page needs no image file: the
     * white origami paper-plane "K" on a black tile. The points
     * are the same ones the launcher icon uses, on its 108 unit grid.
     */
    internal fun buildIconPng(): ByteArray {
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

    internal fun loadAsset(name: String): String? = try {
        assets.open(name).bufferedReader().use { it.readText() }
    } catch (e: Exception) {
        Log.e(TAG, "Could not load asset $name", e)
        null
    }


    override fun onDestroy() {
        if (runningInstance === this) runningInstance = null
        try {
            stopServerAction?.invoke()
        } catch (e: Exception) {
            Log.w(TAG, "Could not stop the server action", e)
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
        activeTransfers.snapshot().forEach { transfer ->
            cancelTransfer(transfer)
        }
        activeTransfers.clear()
        alertTransfer = null
        DuplicateResolutionCoordinator.clear()
        sweepOrphanUploadParts()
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
