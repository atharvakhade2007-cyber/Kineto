package com.example.kineto.service

import io.ktor.server.routing.Routing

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

internal fun KinetoServerService.registerFilesRoutes(builder: Routing) {
    with(builder) {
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
                    it.status != QueuedItem.STATUS_RECEIVED &&
                    // Preview-only sessions live in the cache, not in downloadable files.
                    it.previewSessionId == null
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
                        .put("available", HistoryStore.isAvailable(this@registerFilesRoutes, entry))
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
            HistoryStore.remove(this@registerFilesRoutes, id)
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
            if (!HistoryStore.isAvailable(this@registerFilesRoutes, entry)) {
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
            // Hashing a large file can outlast the lock timeout and must count as work
            // so the idle stop cannot tear down the server mid-read.
            beginWork()
            val hash = try {
                kotlinx.coroutines.withContext(Dispatchers.IO) {
                    HistoryStore.sha256(this@registerFilesRoutes, entry)
                }
            } finally {
                endWork()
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

        // The web UI preflights a history download with HEAD before starting the
        // browser save, so auth/availability errors never turn into a saved error page.
        head("/api/history/download/{id}") {
            if (!pcBrowserAllowed()) {
                call.respond(HttpStatusCode.NotFound)
                return@head
            }
            if (!authorize(call)) return@head
            val id = call.parameters["id"].orEmpty()
            val entry = HistoryStore.find(id)
            if (entry == null) {
                call.respond(HttpStatusCode.NotFound)
                return@head
            }
            // Checking availability may touch the provider; keep work/wake-lock
            // accounting around the whole HEAD, not only the GET stream.
            beginWork()
            try {
                if (!HistoryStore.isAvailable(this@registerFilesRoutes, entry)) {
                    call.respond(HttpStatusCode.NotFound)
                    return@head
                }
                val historyUri = runCatching { Uri.parse(entry.uri) }.getOrNull()
                val totalSize = historyUri?.let { fileSize(it, 0L) }
                    ?.takeIf { it > 0L } ?: entry.sizeBytes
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
                call.respond(object : OutgoingContent.NoContent() {
                    override val status: HttpStatusCode
                        get() = HttpStatusCode.OK
                    override val contentType: ContentType get() = contentType
                    override val contentLength: Long?
                        get() = totalSize.takeIf { it > 0L }
                })
            } finally {
                endWork()
            }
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
            if (!HistoryStore.isAvailable(this@registerFilesRoutes, entry)) {
                call.respondText(
                    "The file is no longer on the phone.",
                    status = HttpStatusCode.NotFound
                )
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
            val totalSize = historyUri?.let { fileSize(it, 0L) }
                ?.takeIf { it > 0L } ?: entry.sizeBytes
            beginWork()
            try {
                call.respondOutputStream(
                    contentType = contentType,
                    status = HttpStatusCode.OK,
                    contentLength = totalSize.takeIf { it > 0L }
                ) {
                    val output = this
                    withContext(Dispatchers.IO) {
                        stream.use { input ->
                            val buffer = ByteArray(BUFFER_SIZE)
                            var sent = 0L
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                output.write(buffer, 0, read)
                                sent += read
                            }
                            if (totalSize > 0L && sent != totalSize) {
                                Log.w(TAG, "History download of ${entry.name} ended at $sent of $totalSize bytes")
                            }
                        }
                    }
                }
            } catch (e: Exception) {
            } finally {
                endWork()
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
                    AppPreferences.isIncognito(this@registerFilesRoutes)
                )
                .toString()
        }

        get("/api/scratchpad") {
            if (!pcBrowserAllowed()) {
                call.respond(HttpStatusCode.NotFound)
                return@get
            }
            if (!authorize(call)) return@get
            AppPreferences.ensureLoaded(this@registerFilesRoutes)
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respondText(scratchpadJson(), ContentType.Application.Json)
        }

        post("/api/scratchpad") {
            if (!pcBrowserAllowed()) {
                call.respond(HttpStatusCode.NotFound)
                return@post
            }
            if (!authorize(call)) return@post
            AppPreferences.ensureLoaded(this@registerFilesRoutes)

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
                AppPreferences.clearScratchpad(this@registerFilesRoutes)
            } else {
                AppPreferences.updateScratchpad(
                    this@registerFilesRoutes,
                    text,
                    AppPreferences.SCRATCHPAD_SOURCE_PC
                )
            }
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respondText(scratchpadJson(), ContentType.Application.Json)
        }

    }
}
