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

internal fun KinetoServerService.registerStreamRoutes(builder: Routing) {
    with(builder) {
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
            val totalSize = fileSize(item.contentUri, 0L).takeIf { it > 0L }
                ?: item.sizeBytes
            val rangeHeader = call.request.headers[HttpHeaders.Range]
            val range = if (totalSize > 0L) ByteRange.parse(rangeHeader, totalSize) else null
            if (range == null && !rangeHeader.isNullOrBlank() && totalSize > 0L) {
                call.response.header(HttpHeaders.ContentRange, "bytes */$totalSize")
                call.respond(HttpStatusCode.RequestedRangeNotSatisfiable)
                return@head
            }
            val start = range?.first ?: 0L
            val end = range?.second ?: if (totalSize > 0L) totalSize - 1L else -1L
            val chunkLength = if (totalSize > 0L) end - start + 1L else null
            // HEAD touches the provider just like GET does, so hold work/wake-lock
            // accounting while it runs and release it even when the file is missing.
            beginWork()
            try {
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
                call.response.header(HttpHeaders.AcceptRanges, "bytes")
                call.response.header("X-Kineto-Resume-Offset", item.bytesTransferred.toString())
                if (range != null) {
                    call.response.header(HttpHeaders.ContentRange, "bytes $start-$end/$totalSize")
                }
                val declaredType = item.mimeType
                    .takeIf { it.isNotBlank() && it != "*/*" && !it.endsWith("/*") }
                    ?: "application/octet-stream"
                val contentType = try {
                    ContentType.parse(declaredType)
                } catch (e: Exception) {
                    ContentType.Application.OctetStream
                }
                // Let Ktor write Content-Length from the content itself. Setting the
                // header by hand makes Ktor add its own "Content-Length: 0" next to it,
                // and browsers reject that duplicate header as a network error.
                call.respond(object : OutgoingContent.NoContent() {
                    override val status: HttpStatusCode
                        get() = if (range == null) HttpStatusCode.OK else HttpStatusCode.PartialContent
                    override val contentType: ContentType get() = contentType
                    override val contentLength: Long? get() = chunkLength
                })
            } finally {
                endWork()
            }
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

            val totalSize = fileSize(item.contentUri, 0L).takeIf { it > 0L }
                ?: item.sizeBytes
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

            // Seek straight to the range start when the provider gives a seekable
            // file descriptor. Skipping gigabytes of bytes for a 10-15 minute seek
            // would stall the player.
            val stream: InputStream? = try {
                openRangeStream(item.contentUri, start)
            } catch (e: Exception) {
                Log.w(TAG, "Could not open ${item.contentUri}", e)
                null
            }
            if (stream == null) {
                if (start > 0L) {
                    // Set the unsatisfied-range header only now, so the response has
                    // one Content-Range header and never advertises a range we cannot read.
                    call.response.header(HttpHeaders.ContentRange, "bytes */$totalSize")
                    call.respondText(
                        "This file cannot seek on the phone. Share it again or download it.",
                        status = HttpStatusCode.RequestedRangeNotSatisfiable
                    )
                } else {
                    call.respondText(
                        "The phone cannot read this file any more. Share it again.",
                        status = HttpStatusCode.NotFound
                    )
                }
                return@get
            }
            if (range != null) {
                call.response.header(
                    HttpHeaders.ContentRange,
                    "bytes $start-$end/$totalSize"
                )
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
                    val output = this
                    withContext(Dispatchers.IO) {
                        stream.use { input ->
                            val buffer = ByteArray(STREAM_BUFFER_SIZE)
                            var remaining = chunkLength
                            var lastRenewAt = SystemClock.elapsedRealtime()
                            while (remaining > 0L) {
                                val want = minOf(remaining, buffer.size.toLong()).toInt()
                                val read = input.read(buffer, 0, want)
                                if (read < 0) break
                                output.write(buffer, 0, read)
                                remaining -= read
                                val now = SystemClock.elapsedRealtime()
                                if (now - lastRenewAt >= 30_000L) {
                                    lastRenewAt = now
                                    renewWakeLock()
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                // The browser closed the player or jumped to a new position. The
                // connection is gone, so this is normal and must not stop the server.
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

            val totalSize = fileSize(item.contentUri, 0L).takeIf { it > 0L }
                ?: item.sizeBytes
            val rangeHeader = call.request.headers[HttpHeaders.Range]
            val range = if (totalSize > 0L) ByteRange.parse(rangeHeader, totalSize) else null
            if (range == null && !rangeHeader.isNullOrBlank() && totalSize > 0L) {
                call.response.header(HttpHeaders.ContentRange, "bytes */$totalSize")
                call.respondText(
                    "That byte range is not in this file.",
                    status = HttpStatusCode.RequestedRangeNotSatisfiable
                )
                return@get
            }
            val start = range?.first ?: 0L
            val end = range?.second ?: if (totalSize > 0L) totalSize - 1L else -1L
            val chunkLength = if (totalSize > 0L) end - start + 1L else null
            val stream: InputStream? = try {
                openRangeStream(item.contentUri, start)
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
            call.response.header(HttpHeaders.AcceptRanges, "bytes")
            if (range != null) {
                call.response.header(HttpHeaders.ContentRange, "bytes $start-$end/$totalSize")
            }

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
            // A bounded Range request (206) is a partial response, not a whole-file
            // download: it must not overwrite progress, promote to COMPLETED, or mark
            // the row FAILED just because bytesTransferred < totalSize.
            val wholeRequest = TransferRanges.isWholeFile(range, totalSize)
            if (wholeRequest) {
                TransferQueueRepository.markStatus(item.id, QueuedItem.STATUS_DOWNLOADING)
                TransferQueueRepository.markProgress(item.id, start, 0L, 0L)
            }
            renewWakeLock()
            val transfer = ActiveTransfer(
                name = item.fileName,
                outgoing = true,
                totalBytes = totalSize,
                queueItemId = item.id.takeIf { wholeRequest },
                notificationKey = "download:${item.id}:${transferSeq.incrementAndGet()}",
                streamId = item.id
            )
            beginTransfer(transfer)
            var completed = false
            // Absolute byte offset already acknowledged to the PC.
            var sentBytes = start
            try {
                call.respondOutputStream(
                    contentType = contentType,
                    status = if (range == null) HttpStatusCode.OK else HttpStatusCode.PartialContent,
                    contentLength = chunkLength
                ) {
                    val output = this
                    withContext(Dispatchers.IO) {
                        stream.use { input ->
                            val buffer = ByteArray(BUFFER_SIZE)
                            var remaining = chunkLength ?: Long.MAX_VALUE
                            var lastRenewAt = SystemClock.elapsedRealtime()
                            while (remaining > 0L) {
                                if (transfer.cancelled) throw IOException("Transfer stopped")
                                val want = minOf(remaining, buffer.size.toLong()).toInt()
                                val read = input.read(buffer, 0, want)
                                if (read < 0) break
                                output.write(buffer, 0, read)
                                remaining -= read
                                sentBytes += read
                                reportTransferProgress(transfer, sentBytes)
                                val now = SystemClock.elapsedRealtime()
                                if (now - lastRenewAt >= 30_000L) {
                                    lastRenewAt = now
                                    renewWakeLock()
                                }
                            }
                        }
                    }
                }
                completed = TransferRanges.isCompletedWhole(
                    wholeRequest,
                    totalSize,
                    sentBytes
                )
                if (wholeRequest && !completed) {
                    Log.w(TAG, "Download of ${item.fileName} ended at $sentBytes of $totalSize bytes")
                }
            } catch (e: Exception) {
                if (transfer.cancelled) {
                } else {
                    Log.e(TAG, "Failed to stream ${item.fileName}", e)
                }
            }
            finishTransfer(transfer, completed)

            if (completed) {
                if (sharedItem) {
                    // Shared items stay visible in the Phone tab with a badge.
                    TransferQueueRepository.markPcSent(item.id)
                } else {
                    // Done row stays for two seconds, then moves to History.
                    TransferQueueRepository.markCompleted(item.id)
                }
            } else if (wholeRequest) {
                // Keep the failed row and its last acknowledged offset so Retry resumes.
                TransferQueueRepository.markProgress(item.id, sentBytes.coerceAtLeast(0L), 0L, 0L)
                TransferQueueRepository.markFailed(
                    item.id,
                    if (transfer.cancelled) {
                        "Cancelled. Retry resumes."
                    } else {
                        "Stopped at ${TransferFormat.bytes(sentBytes)} of ${TransferFormat.bytes(totalSize)}. Retry resumes."
                    }
                )
            }
        }

    }
}

internal fun KinetoServerService.registerQueueRoutes(builder: Routing) {
    with(builder) {
        // Cancels only the active transfer that matches the id/key: a download
        // queue item id, a stream id, or a notification transfer key.
        post("/api/cancel") {
            if (!pcBrowserAllowed()) {
                call.respondText(pcBrowserClosedText(), status = HttpStatusCode.NotFound)
                return@post
            }
            if (!authorize(call)) return@post
            if (!originAllowed(call)) {
                call.respondText("Cross-origin request blocked.", status = HttpStatusCode.Forbidden)
                return@post
            }
            val capped = call.readBodyCapped(4096L)
            if (capped.tooLarge) {
                call.respondText("That request is too large.", status = HttpStatusCode.PayloadTooLarge)
                return@post
            }
            val body = runCatching { JSONObject(capped.text ?: "") }.getOrNull()
            val target = listOf(
                body?.optString("id").orEmpty(),
                body?.optString("transferId").orEmpty(),
                body?.optString("key").orEmpty(),
                call.request.queryParameters["id"].orEmpty(),
                call.request.queryParameters["key"].orEmpty()
            ).map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
            if (target.isEmpty()) {
                call.respondText(
                    "Say which transfer to cancel.",
                    status = HttpStatusCode.BadRequest
                )
                return@post
            }
            val cancelled = cancelTransferById(target)
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respondText(
                JSONObject()
                    .put("ok", true)
                    .put("cancelled", cancelled)
                    .put("id", target)
                    .toString(),
                ContentType.Application.Json
            )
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
