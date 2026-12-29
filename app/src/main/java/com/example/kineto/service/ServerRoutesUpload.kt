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

internal fun KinetoServerService.registerUploadRoutes(builder: Routing) {
    with(builder) {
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
            val safeName = sanitizeFileName(rawName)
            val mime = body?.optString("mime").orEmpty().ifBlank { guessMimeType(safeName) }
            keepAlive(POST_OFFER_GRACE_MS)
            if (!NearbyFileStore.isVideoLike(safeName, mime)) {
                // Only video-like files need the Download / Preview choice; the same
                // rule is used by the PC page and the phone prompt.
                call.respondText(
                    JSONObject().put("id", "").put("state", "download").toString(),
                    ContentType.Application.Json
                )
                return@post
            }
            val promptId = VideoTransferCoordinator.ask(
                safeName,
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

        // Preview is copy-free: this route only starts an in-memory stream session.
        // The PC browser keeps the File and later answers byte-slice requests sent
        // over its SSE channel; nothing is uploaded or written to disk.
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
            val expectedBytes = call.request.headers["X-Kineto-Expected-Size"]
                ?.toLongOrNull()
                ?.takeIf { it > 0L }
                ?: call.request.queryParameters["size"]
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
            if (expectedBytes <= 0L) {
                call.respondText(
                    "Empty files are not supported.",
                    status = HttpStatusCode.BadRequest
                )
                return@post
            }
            val promptId = call.request.queryParameters["prompt"]
            if (!promptId.isNullOrBlank()) {
                val state = VideoTransferCoordinator.stateOf(promptId)
                if (state != "stream") {
                    call.respondText(
                        if (state == null) {
                            "The video choice expired. Choose again on the phone."
                        } else {
                            "The phone did not choose Play without downloading."
                        },
                        status = HttpStatusCode.Conflict
                    )
                    return@post
                }
            }
            val sourceId = (call.request.queryParameters["src"]
                ?: call.request.headers["X-Kineto-Stream-Source"]
                ?: clientIdOf(call)).trim().take(128)
            if (sourceId.isBlank()) {
                call.respondText(
                    "The preview source is missing. Reload the page and try again.",
                    status = HttpStatusCode.BadRequest
                )
                return@post
            }
            val safeName = sanitizeFileName(rawName)
            val mime = call.request.queryParameters["mime"]
                ?.takeIf { it.isNotBlank() }
                ?: guessMimeType(safeName)
            val handle = VideoTransferCoordinator.beginSession(
                name = safeName,
                mimeType = mime,
                totalBytes = expectedBytes,
                mode = "stream",
                sourceId = sourceId
            )
            if (handle == null) {
                call.respondText(
                    "Could not start the video preview.",
                    status = HttpStatusCode.InternalServerError
                )
                return@post
            }
            call.respondText(
                JSONObject()
                    .put("id", handle.id)
                    .put("name", safeName)
                    .put("streamed", safeName)
                    .put("mode", handle.mode)
                    .toString(),
                ContentType.Application.Json
            )
        }

        // One on-demand slice of the PC File, streamed back to the phone proxy.
        post("/api/upload/stream/chunk") {
            if (!pcBrowserAllowed()) {
                call.respondText(pcBrowserClosedText(), status = HttpStatusCode.NotFound)
                return@post
            }
            if (!authorize(call)) return@post
            val sessionId = call.request.queryParameters["session"]?.take(128).orEmpty()
            val requestId = call.request.queryParameters["request"]?.take(128).orEmpty()
            val offset = call.request.queryParameters["offset"]?.toLongOrNull()
            val length = call.request.queryParameters["length"]?.toIntOrNull()
            if (sessionId.isBlank() || requestId.isBlank() || offset == null || offset < 0L ||
                length == null || length <= 0 ||
                length > PreviewChunkCache.DEFAULT_CHUNK_SIZE
            ) {
                call.respondText("Invalid preview chunk.", status = HttpStatusCode.BadRequest)
                return@post
            }
            val data = call.readBinaryBodyCapped(length.toLong() + 1L)
            if (data == null || data.size != length) {
                call.respondText(
                    "Invalid preview chunk size.",
                    status = HttpStatusCode.BadRequest
                )
                return@post
            }
            when (VideoTransferCoordinator.onChunk(sessionId, requestId, offset, data)) {
                ChunkResult.ACCEPTED -> call.respondText(
                    JSONObject().put("ok", true).toString(),
                    ContentType.Application.Json
                )
                ChunkResult.UNKNOWN_SESSION -> call.respondText(
                    "This preview stream has ended.",
                    status = HttpStatusCode.Gone
                )
                ChunkResult.STALE_REQUEST -> call.respondText(
                    "This preview chunk is no longer requested.",
                    status = HttpStatusCode.Conflict
                )
                ChunkResult.INVALID_CHUNK -> call.respondText(
                    "This preview chunk does not match the request.",
                    status = HttpStatusCode.BadRequest
                )
            }
        }

        // Pagehide/beforeunload beacon: this tab's preview source is gone.
        post("/api/upload/stream/close") {
            if (!pcBrowserAllowed()) {
                call.respondText(pcBrowserClosedText(), status = HttpStatusCode.NotFound)
                return@post
            }
            if (!authorize(call)) return@post
            val sourceId = call.request.queryParameters["src"]?.trim().orEmpty().take(128)
            if (sourceId.isNotBlank()) VideoTransferCoordinator.closeSource(sourceId)
            call.respondText(
                JSONObject().put("ok", true).toString(),
                ContentType.Application.Json
            )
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
            // On a resumed upload X-Kineto-Expected-Size is the full file size;
            // Content-Length is only the remaining slice.
            val expectedBytes = call.request.headers["X-Kineto-Expected-Size"]
                ?.toLongOrNull()
                ?.takeIf { it > 0L }
                ?: call.request.headers[HttpHeaders.ContentLength]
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
                when (val state = VideoTransferCoordinator.stateOf(promptId)) {
                    // Download is a plain save: it never starts a player session.
                    "download" -> Unit
                    "stream" -> {
                        call.respondText(
                            "The phone chose Preview without downloading.",
                            status = HttpStatusCode.Conflict
                        )
                        return@post
                    }
                    "decline" -> {
                        call.respondText(
                            "The video choice was declined on the phone.",
                            status = HttpStatusCode.Conflict
                        )
                        return@post
                    }
                    null -> {
                        call.respondText(
                            "The video choice expired. Choose again on the phone.",
                            status = HttpStatusCode.Conflict
                        )
                        return@post
                    }
                    else -> {
                        call.respondText(
                            "The phone has not answered the video choice ($state).",
                            status = HttpStatusCode.Conflict
                        )
                        return@post
                    }
                }
            }
            if (expectedBytes <= 0L) {
                // Explicit zero-byte policy: Kineto does not accept empty files, so the
                // PC fails clearly instead of retrying an empty body forever.
                call.response.header("X-Kineto-Offset", "0")
                call.respondText(
                    "Empty files are not supported.",
                    status = HttpStatusCode.BadRequest
                )
                return@post
            }
            // Temp .part lives in internal filesDir; the final file lands in public
            // Downloads (MediaStore) or the app's external Downloads folder. Check the
            // free space on both volumes, not only the internal one.
            if (expectedBytes > 0L) {
                val need = expectedBytes + MIN_FREE_AFTER_UPLOAD_BYTES
                val tempFree = availableBytesAt(filesDir.absolutePath)
                val destinationDir = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    Environment.getExternalStorageDirectory()
                } else {
                    getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: filesDir
                }
                val destinationFree = availableBytesAt(destinationDir.absolutePath)
                if (need > tempFree || need > destinationFree) {
                    call.respondText(
                        "Not enough free space on the phone.",
                        status = HttpStatusCode.InsufficientStorage
                    )
                    return@post
                }
            }
            renewWakeLock()
            val uploadName = sanitizeFileName(rawName)
            val uploadKey = call.request.headers["X-Kineto-Upload-Key"]
                ?.trim()
                ?.take(400)
                ?.takeIf { it.isNotEmpty() }
                ?: UploadParts.uploadKey(
                    clientIdOf(call),
                    uploadName,
                    expectedBytes,
                    call.request.headers["X-Kineto-Last-Modified"]?.toLongOrNull() ?: 0L,
                    call.request.headers["X-Kineto-Fingerprint"].orEmpty()
                )
            val itemId = UploadParts.itemIdFor(uploadKey)
            val partDir = File(filesDir, "upload_parts").apply { mkdirs() }
            val partFile = UploadParts.partFile(partDir, itemId)
            // A .part may only be appended to when its sidecar names the same upload
            // key, file name and declared size. Missing or stale metadata resets it.
            val meta = UploadParts.readMeta(partDir, itemId)
            val metaValid = UploadParts.validate(meta, uploadKey, uploadName, expectedBytes)
            if (!metaValid) {
                UploadParts.deletePartAndMeta(partDir, itemId)
            }
            val offset = call.request.headers["X-Kineto-Offset"]
                ?.toLongOrNull()
                ?.coerceAtLeast(0L)
                ?: call.request.queryParameters["offset"]?.toLongOrNull()
                    ?.coerceAtLeast(0L)
                ?: 0L
            var currentOffset = if (metaValid && partFile.exists()) partFile.length() else 0L
            if (expectedBytes > 0L && currentOffset >= expectedBytes) {
                // A full or oversized .part already present at request start comes
                // from a failed save or a crash. Never feed it into another save
                // attempt: drop it and report offset 0 so the client re-sends bytes.
                UploadParts.deletePartAndMeta(partDir, itemId)
                currentOffset = 0L
            }
            if (offset != currentOffset) {
                // Safe append check: tell the PC the real partial length. It can then
                // resume from here, or start again from zero when no partial exists.
                call.response.header("X-Kineto-Offset", currentOffset.toString())
                call.respondText(
                    "Resume offset changed.",
                    status = HttpStatusCode.Conflict
                )
                return@post
            }
            val item = QueuedItem(
                id = itemId,
                fileName = uploadName,
                mimeType = guessMimeType(uploadName),
                sizeBytes = expectedBytes,
                contentUri = Uri.fromFile(partFile),
                status = QueuedItem.STATUS_RECEIVING,
                bytesTransferred = offset,
                source = QueuedItem.SOURCE_PC,
                incoming = true,
                partialPath = partFile.absolutePath
            )
            // Claim the queue row before touching the sidecar so an active duplicate
            // cannot leave fresh metadata behind or overwrite a live transfer.
            if (!TransferQueueRepository.beginIncoming(item)) {
                call.response.header("X-Kineto-Offset", currentOffset.toString())
                call.respondText(
                    "Another transfer for this file is still active.",
                    status = HttpStatusCode.Conflict
                )
                return@post
            }
            if (!UploadParts.writeMeta(
                    partDir,
                    itemId,
                    UploadPartMeta(uploadKey, uploadName, expectedBytes, System.currentTimeMillis())
                )
            ) {
                UploadParts.deletePartAndMeta(partDir, itemId)
                TransferQueueRepository.remove(itemId)
                call.respondText(
                    "Could not prepare the upload on the phone.",
                    status = HttpStatusCode.InternalServerError
                )
                return@post
            }
            val transfer = ActiveTransfer(
                name = uploadName,
                outgoing = false,
                totalBytes = expectedBytes,
                queueItemId = itemId,
                notificationKey = "upload:${itemId}:${transferSeq.incrementAndGet()}"
            )
            transfer.bytes = offset
            beginTransfer(transfer)
            var received = offset
            var failure: String? = null
            var emptyRejected = false
            var resetFullPartOnRetry = false
            try {
                val completePart = expectedBytes > 0L && offset == expectedBytes
                if (!completePart) {
                    val channel = call.receiveChannel()
                    val remainingExpected = if (expectedBytes > 0L) expectedBytes - offset else 0L
                    withContext(Dispatchers.IO) {
                        FileOutputStream(partFile, offset > 0L).use { output ->
                            copyChannelUpload(
                                channel,
                                output,
                                remainingExpected,
                                transfer
                            ) { relative ->
                                received = offset + relative
                                reportTransferProgress(transfer, received)
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                failure = e.message?.takeIf { it.isNotBlank() } ?: "Upload failed"
                if (offset == 0L && received <= 0L &&
                    failure.contains("Empty upload", ignoreCase = true)
                ) {
                    emptyRejected = true
                } else {
                    Log.e(TAG, "Upload failed", e)
                }
            }
            if (failure == null) {
                val totalReceived = if (expectedBytes > 0L) {
                    minOf(received, partFile.length())
                } else {
                    partFile.length()
                }
                if (totalReceived <= 0L ||
                    (expectedBytes > 0L && totalReceived != expectedBytes)
                ) {
                    failure = if (totalReceived <= 0L) {
                        "Empty files are not supported."
                    } else {
                        "The upload is incomplete on the phone."
                    }
                    emptyRejected = totalReceived <= 0L
                } else {
                    // Bytes are complete: SAVING -> saveUpload -> COMMITTING -> commit.
                    markTransferPhase(transfer, TransferPhase.SAVING)
                    val duplicateHeader = call.request.headers["X-Kineto-Duplicate"]
                    val saved = try {
                        saveUpload(
                            rawName = uploadName,
                            expectedSize = totalReceived,
                            requestedDuplicate = duplicateHeader,
                            write = { output ->
                                partFile.inputStream().use { input ->
                                    copyUpload(input, output, totalReceived, transfer)
                                }
                            },
                            onPhase = { phase -> markTransferPhase(transfer, phase) }
                        )
                    } catch (e: Exception) {
                        Log.e(TAG, "Could not save upload", e)
                        null
                    }
                    if (saved != null) {
                        // Commit is done first; clean the resumable part + sidecar and
                        // check the result before the row becomes terminal.
                        val cleaned = UploadParts.deletePartAndMeta(partDir, itemId)
                        if (!cleaned) {
                            Log.w(TAG, "Could not remove upload part for $itemId")
                        }
                        if (saved.skipped) {
                            TransferQueueRepository.remove(itemId)
                            transfer.skipped = true
                            finishTransfer(transfer, true)
                            call.respondText(
                                JSONObject()
                                    .put("skipped", true)
                                    .put("saved", saved.name)
                                    .toString(),
                                ContentType.Application.Json
                            )
                            return@post
                        }
                        val actualName = saved.name
                        TransferQueueRepository.completeIncoming(
                            itemId,
                            actualName,
                            guessMimeType(actualName),
                            saved.sizeBytes,
                            saved.uri
                        )
                        finishTransfer(transfer, true)
                        call.respondText(
                            JSONObject()
                                .put("saved", actualName)
                                .put("size", saved.sizeBytes)
                                .toString(),
                            ContentType.Application.Json
                        )
                        return@post
                    }
                    failure = "Could not save the file on the phone."
                    resetFullPartOnRetry = true
                }
            }
            transfer.error = failure
            if (emptyRejected) {
                UploadParts.deletePartAndMeta(partDir, itemId)
                TransferQueueRepository.remove(itemId)
            } else if (resetFullPartOnRetry) {
                // The bytes are complete but MediaStore save failed. Keeping the full
                // .part would make every Retry an empty-body request that fails again;
                // drop it and report offset 0 so the next Retry uploads real bytes.
                UploadParts.deletePartAndMeta(partDir, itemId)
                TransferQueueRepository.markProgress(itemId, 0L, 0L, 0L)
            } else {
                val kept = partFile.length()
                TransferQueueRepository.markProgress(itemId, kept.coerceAtLeast(offset), 0L, 0L)
            }
            finishTransfer(transfer, false)
            if (emptyRejected) {
                call.response.header("X-Kineto-Offset", "0")
                call.respondText(
                    JSONObject()
                        .put("error", "Empty files are not supported.")
                        .put("offset", 0L)
                        .toString(),
                    ContentType.Application.Json,
                    status = HttpStatusCode.BadRequest
                )
                return@post
            }
            val kept = if (resetFullPartOnRetry) 0L else partFile.length()
            val saveRetry = !resetFullPartOnRetry && expectedBytes > 0L && kept >= expectedBytes
            TransferQueueRepository.markFailed(
                itemId,
                when {
                    resetFullPartOnRetry ->
                        "Could not save the file on the phone. Press Retry to upload it again."
                    saveRetry ->
                        "Received on the phone but not saved yet. Press Retry to save again."
                    else ->
                        "Stopped at ${TransferFormat.bytes(kept)}. Tap Retry on the PC to resume."
                }
            )
            call.response.header("X-Kineto-Offset", kept.toString())
            call.respondText(
                JSONObject()
                    .put("error", failure)
                    .put("offset", kept)
                    .put("saveRetry", saveRetry)
                    .toString(),
                ContentType.Application.Json,
                status = HttpStatusCode.InternalServerError
            )
        }

    }
}
