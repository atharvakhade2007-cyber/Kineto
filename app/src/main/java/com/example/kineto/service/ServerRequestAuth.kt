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
import com.example.kineto.service.KinetoServerService.Companion.KEY_PASSWORD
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

/**
 * The server listens on 0.0.0.0. Phone-to-phone endpoints stay open while
 * receiving is on. The PC page is open only while the PC server is on.
 */
internal fun KinetoServerService.pcBrowserAllowed(): Boolean = TransferQueueRepository.serverRunning.value

internal fun KinetoServerService.pcBrowserClosedText(): String =
    "Turn on the Kineto server to use the PC page."

/**
 * The PC browser's persistent id. It travels in the X-Kineto-Client-Id header, or as
 * the `cid` query parameter for downloads and streams that the browser opens as plain
 * links (which cannot carry custom headers). Missing on older clients, which fall
 * back to the session PIN.
 */
internal fun KinetoServerService.clientIdOf(call: ApplicationCall): String {
    val fromHeader = call.request.headers["X-Kineto-Client-Id"]?.trim().orEmpty()
    val raw = fromHeader.ifEmpty {
        call.request.queryParameters["cid"]?.trim().orEmpty()
    }
    return raw.take(128)
}

internal fun KinetoServerService.clientNameOf(call: ApplicationCall): String {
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
/**
 * Reads the session token. An explicit header wins over the cookie, which wins over
 * the query fallback, so a native client can select a token without stale cookies
 * overriding it.
 */
internal fun KinetoServerService.tokenOf(call: ApplicationCall): String = ServerAuth.pickToken(
    call.request.headers[ServerAuth.HEADER_NAME],
    call.request.cookies[ServerAuth.COOKIE_NAME],
    call.request.queryParameters["token"]
)

internal fun KinetoServerService.clearSessionCookie(call: ApplicationCall) {
    val parts = mutableListOf(
        "${ServerAuth.COOKIE_NAME}=",
        "Path=/",
        "HttpOnly",
        "SameSite=Lax",
        "Max-Age=0"
    )
    if (isHttpsRequest(call)) parts.add("Secure")
    call.response.header(HttpHeaders.SetCookie, parts.joinToString("; "))
}

internal fun KinetoServerService.setSessionCookie(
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
internal fun KinetoServerService.originAllowed(call: ApplicationCall): Boolean {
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
internal suspend fun KinetoServerService.redirectHttpToHttps(call: ApplicationCall): Boolean {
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

internal fun KinetoServerService.isLoopbackHost(host: String): Boolean =
    host == "127.0.0.1" || host == "::1" || host == "localhost"

/** True for direct TLS or a request forwarded by the local HTTPS relay. */
internal fun KinetoServerService.isHttpsRequest(call: ApplicationCall): Boolean =
    call.request.origin.scheme.equals("https", ignoreCase = true) ||
        (isLoopbackHost(call.request.origin.remoteHost) &&
            call.request.headers["X-Forwarded-Proto"]?.equals("https", ignoreCase = true) == true)

/**
 * When HTTPS is active, plain HTTP API calls are redirected (GET/HEAD) or
 * rejected. Phone-to-phone /api/peer routes stay on plain HTTP by design.
 */
internal suspend fun KinetoServerService.requireHttpsForApi(call: ApplicationCall): Boolean {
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
internal class CappedBody(val text: String?, val tooLarge: Boolean)

internal suspend fun ApplicationCall.readBodyCapped(maxBytes: Long): CappedBody {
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

/** Byte-capped binary request body for preview chunk slices. */
internal suspend fun ApplicationCall.readBinaryBodyCapped(maxBytes: Long): ByteArray? {
    return try {
        val input = receiveChannel().toInputStream()
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) return null
            out.write(buffer, 0, read)
        }
        out.toByteArray()
    } catch (e: Exception) {
        null
    }
}

/** Session token check used by every protected PC route and WebSocket upgrade. */
internal suspend fun KinetoServerService.authorize(call: ApplicationCall): Boolean {
    if (requireHttpsForApi(call)) return false
    if (!originAllowed(call)) {
        call.respondText("Cross-origin request blocked.", status = HttpStatusCode.Forbidden)
        return false
    }
    val session = ServerAuth.validate(this@authorize, tokenOf(call))
    if (session == null) {
        call.respond(HttpStatusCode.Unauthorized)
        return false
    }
    lastActivityMs = SystemClock.elapsedRealtime()
    return true
}

internal fun KinetoServerService.normalizePin(raw: String): String? {
    val clean = raw.trim().replace(Regex("\\s+"), "")
    return clean.takeIf { it.length == 4 && it.all { ch -> ch in '0'..'9' } }
}

internal fun KinetoServerService.transportLabelFor(call: ApplicationCall): String {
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

internal fun KinetoServerService.clientAddress(call: ApplicationCall): String = try {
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

internal suspend fun KinetoServerService.respondJson(
    call: ApplicationCall,
    status: HttpStatusCode,
    body: JSONObject
) {
    call.response.header(HttpHeaders.CacheControl, "no-store")
    call.respondText(body.toString(), ContentType.Application.Json, status)
}

internal suspend fun KinetoServerService.clipboardAllowed(call: ApplicationCall): Boolean {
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
internal suspend fun KinetoServerService.handleUnlock(call: ApplicationCall) {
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
    respondJson(
        call,
        HttpStatusCode.OK,
        JSONObject()
            .put("ok", true)
            .put("mode", session.mode)
            .put("deviceName", deviceDisplayName(this@handleUnlock))
            .put("expiresAt", session.expiresAt)
            .put(
                "clipboardSync",
                session.clipboardSync &&
                    ClipboardHandoff.isEnabledForPc(this)
            )
    )
}
