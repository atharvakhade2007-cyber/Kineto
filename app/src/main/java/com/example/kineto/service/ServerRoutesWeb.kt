package com.example.kineto.service

import io.ktor.server.routing.Routing

import android.app.Notification
import android.util.Log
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
import com.example.kineto.service.KinetoServerService.ActiveTransfer
import com.example.kineto.service.KinetoServerService.AttemptState
import com.example.kineto.service.KinetoServerService.SavedUpload
import com.example.kineto.service.KinetoServerService.Companion.TAG
import com.example.kineto.service.KinetoServerService.Companion.PORT
import com.example.kineto.service.KinetoServerService.Companion.ACTION_START
import com.example.kineto.service.KinetoServerService.Companion.ACTION_STOP
import com.example.kineto.service.KinetoServerService.Companion.ACTION_STOP_TRANSFER
import com.example.kineto.service.KinetoServerService.Companion.EXTRA_TRANSFER_KEY
import com.example.kineto.service.KinetoServerService.Companion.ACTION_TURN_OFF_RECEIVING
import com.example.kineto.service.KinetoServerService.Companion.EXTRA_ALLOW_PC
import com.example.kineto.service.KinetoServerService.Companion.ACTION_TETHER_STATE_CHANGED
import com.example.kineto.service.KinetoServerService.Companion.ASSET_INDEX_HTML
import com.example.kineto.service.KinetoServerService.Companion.ASSET_APP_CSS
import com.example.kineto.service.KinetoServerService.Companion.ASSET_APP_SCRIPTS
import com.example.kineto.service.KinetoServerService.Companion.MANIFEST_JSON
import com.example.kineto.service.KinetoServerService.Companion.BUFFER_SIZE
import com.example.kineto.service.KinetoServerService.Companion.STREAM_BUFFER_SIZE
import com.example.kineto.service.KinetoServerService.Companion.UPLOAD_STALL_TIMEOUT_MS
import com.example.kineto.service.KinetoServerService.Companion.HTTPS_PORT
import com.example.kineto.service.KinetoServerService.Companion.WAKE_LOCK_TAG
import com.example.kineto.service.KinetoServerService.Companion.WIFI_LOCK_TAG
import com.example.kineto.service.KinetoServerService.Companion.WAKE_LOCK_TIMEOUT_MS
import com.example.kineto.service.KinetoServerService.Companion.CERT_ALIAS
import com.example.kineto.service.KinetoServerService.Companion.KEY_FILE
import com.example.kineto.service.KinetoServerService.Companion.FINGERPRINT_ALGORITHM
import com.example.kineto.service.KinetoServerService.Companion.PROGRESS_INTERVAL_MS
import com.example.kineto.service.KinetoServerService.Companion.MAX_UPLOAD_NAME_RETRIES
import com.example.kineto.service.KinetoServerService.Companion.MAX_FAILED_ATTEMPTS
import com.example.kineto.service.KinetoServerService.Companion.BASE_LOCKOUT_MS
import com.example.kineto.service.KinetoServerService.Companion.MAX_LOCKOUT_MS
import com.example.kineto.service.KinetoServerService.Companion.MAX_UPLOAD_BYTES
import com.example.kineto.service.KinetoServerService.Companion.MIN_FREE_AFTER_UPLOAD_BYTES
import com.example.kineto.service.KinetoServerService.Companion.IDLE_CHECK_INTERVAL_MS
import com.example.kineto.service.KinetoServerService.Companion.STOP_GRACE_MS
import com.example.kineto.service.KinetoServerService.Companion.POST_OFFER_GRACE_MS
import com.example.kineto.service.KinetoServerService.Companion.PEER_RECEIVE_MAX_MS
import com.example.kineto.service.KinetoServerService.Companion.USB_PROMPT_NOTIFICATION_ID
import com.example.kineto.service.KinetoServerService.Companion.CHANNEL_USB_ID
import com.example.kineto.service.KinetoServerService.Companion.cancelActiveTransfer
import com.example.kineto.service.KinetoServerService.Companion.cancelTransfer
import com.example.kineto.service.KinetoServerService.Companion.hasActiveWork
import com.example.kineto.service.KinetoServerService.Companion.isReceivingTransfer
import com.example.kineto.service.KinetoServerService.Companion.resyncNotification
import com.example.kineto.service.KinetoServerService.Companion.refreshNetworkBinding
import com.example.kineto.service.KinetoServerService.Companion.startPc
import com.example.kineto.service.KinetoServerService.Companion.deviceDisplayName
import com.example.kineto.service.KinetoServerService.Companion.notifyUsbTetherPrompt
import com.example.kineto.service.KinetoServerService.Companion.clearUsbTetherPrompt
import com.example.kineto.service.KinetoServerService.Companion.stopPc
import com.example.kineto.service.KinetoServerService.Companion.stopIfUnused

internal fun KinetoServerService.registerWebRoutes(builder: Routing) {
    with(builder) {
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

        // Stylesheet and script sit next to index.html in assets and load from the page.
        get("/app.css") {
            if (!pcBrowserAllowed()) {
                call.respondText(pcBrowserClosedText(), status = HttpStatusCode.NotFound)
                return@get
            }
            if (redirectHttpToHttps(call)) return@get
            val css = loadAsset(ASSET_APP_CSS)
            if (css == null) {
                call.respond(HttpStatusCode.NotFound)
            } else {
                call.response.header(HttpHeaders.CacheControl, "no-cache")
                call.respondText(css, ContentType.Text.CSS)
            }
        }

        ASSET_APP_SCRIPTS.forEach { scriptName ->
            get("/$scriptName") {
                if (!pcBrowserAllowed()) {
                    call.respondText(pcBrowserClosedText(), status = HttpStatusCode.NotFound)
                    return@get
                }
                if (redirectHttpToHttps(call)) return@get
                val script = loadAsset(scriptName)
                if (script == null) {
                    call.respond(HttpStatusCode.NotFound)
                } else {
                    call.response.header(HttpHeaders.CacheControl, "no-cache")
                    call.respondText(script, ContentType.Application.JavaScript)
                }
            }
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
            val session = ServerAuth.validate(this@registerWebRoutes, tokenOf(call))
            if (session != null) lastActivityMs = SystemClock.elapsedRealtime()
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respondText(
                JSONObject()
                    .put("authenticated", session != null)
                    .put("mode", session?.mode ?: "")
                    .put("deviceName", deviceDisplayName(this@registerWebRoutes))
                    .put("transport", transportLabelFor(call))
                    .put("incognito", AppPreferences.incognitoMode.value)
                    .put("fingerprint", certificateFingerprint.orEmpty())
                    .put("https", isHttpsRequest(call))
                    .put("expiresAt", session?.expiresAt ?: 0L)
                    .put(
                        "guestTtlMinutes",
                        AppPreferences.guestTtlMinutesFor(this@registerWebRoutes)
                    )
                    .put(
                        "clipboardSync",
                        ClipboardHandoff.isEnabledForPc(this@registerWebRoutes)
                    )
                    .put(
                        "clipboardSession",
                        session != null && session.clipboardSync &&
                            ClipboardHandoff.isEnabledForPc(this@registerWebRoutes)
                    )
                    .toString(),
                ContentType.Application.Json
            )
        }

        // Lock/Logout: revoke the presented token server-side and expire the cookie,
        // so a browser lock also invalidates copies of the token elsewhere.
        post("/api/auth/logout") {
            if (requireHttpsForApi(call)) return@post
            if (!originAllowed(call)) {
                call.respondText("Cross-origin request blocked.", status = HttpStatusCode.Forbidden)
                return@post
            }
            val token = tokenOf(call)
            val revoked = if (token.isNotBlank()) {
                ServerAuth.revokeToken(this@registerWebRoutes, token)
            } else {
                false
            }
            clearSessionCookie(call)
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respondText(
                JSONObject().put("ok", true).put("revoked", revoked).toString(),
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
            val streamToken = tokenOf(call)
            val sourceId = call.request.queryParameters["src"]?.trim().orEmpty().take(128)
            val attachment = if (sourceId.isNotEmpty()) {
                VideoTransferCoordinator.attachSource(sourceId)
            } else {
                null
            }
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.response.header("X-Accel-Buffering", "no")
            try {
                call.respondTextWriter(ContentType.Text.EventStream) {
                    var lastFiles = -1L
                    var lastClip = -1L
                    var lastScratch = -1L
                    var lastBeat = 0L
                    try {
                        while (TransferQueueRepository.serverRunning.value) {
                            // A locked session, rotated PIN or server stop must close the
                            // stream so the browser can surface the 401/login gate.
                            if (ServerAuth.validate(this@registerWebRoutes, streamToken) == null) {
                                break
                            }
                            if (attachment != null) {
                                // Chunk requests pushed to the PC tab that owns the File.
                                val event = withTimeoutOrNull(120L) {
                                    attachment.events.receive()
                                }
                                if (event != null) {
                                    val events = ArrayList<StreamSourceEvent>()
                                    events.add(event)
                                    while (true) {
                                        val more = attachment.events.tryReceive().getOrNull() ?: break
                                        events.add(more)
                                    }
                                    events.forEach { item ->
                                        when (item) {
                                            is StreamSourceEvent.Request -> {
                                                write("event: stream-request\n")
                                                write(
                                                    "data: " + JSONObject()
                                                        .put("sessionId", item.sessionId)
                                                        .put("requestId", item.requestId)
                                                        .put("start", item.start)
                                                        .put("end", item.end)
                                                        .put("length", item.length)
                                                        .toString() + "\n\n"
                                                )
                                            }
                                            is StreamSourceEvent.Closed -> {
                                                write("event: stream-close\n")
                                                write(
                                                    "data: " + JSONObject()
                                                        .put("sessionId", item.sessionId)
                                                        .toString() + "\n\n"
                                                )
                                            }
                                        }
                                    }
                                    flush()
                                }
                            } else {
                                delay(120L)
                            }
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
                            // A bound source tab gets a faster keep-alive so a closed
                            // tab is detected promptly and the phone can show the
                            // "source device disconnected" message with Retry.
                            val beatInterval = if (attachment != null) 2_000L else 15_000L
                            if (now - lastBeat >= beatInterval) {
                                write(": keep-alive\n\n")
                                flush()
                                lastBeat = now
                            }
                        }
                    } catch (e: Exception) {
                        // The browser closed the tab or the preview stopped. The event
                        // stream is gone, so keep the server alive and log it.
                        Log.w("ServerRoutesWeb", "Preview event stream ended", e)
                    }
                }
            } finally {
                if (attachment != null) {
                    VideoTransferCoordinator.detachSource(sourceId, attachment.token)
                }
            }
        }

    }
}
