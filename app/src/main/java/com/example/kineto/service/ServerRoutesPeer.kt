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

internal fun KinetoServerService.registerPeerRoutes(builder: Routing) {
    with(builder) {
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
                NearbyTransferManager.autoEnableTapReceive(this@registerPeerRoutes)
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
                    this@registerPeerRoutes,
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

        // Step 3a: report the partial length so the sender can append after a retry.
        get("/api/peer/offset/{id}") {
            val id = call.parameters["id"].orEmpty()
            if (LanInbox.decision(id) != true) {
                call.respondText("This transfer was not accepted.", status = HttpStatusCode.Forbidden)
                return@get
            }
            val rawPeerName = call.request.queryParameters["name"] ?: "received-file"
            if (!LanInbox.isSafeIncomingName(rawPeerName)) {
                call.respondText("That file name is not allowed.", status = HttpStatusCode.BadRequest)
                return@get
            }
            val expected = call.request.queryParameters["expected"]?.toLongOrNull() ?: 0L
            if (expected <= 0L || expected > MAX_UPLOAD_BYTES) {
                call.respondText("Bad size.", status = HttpStatusCode.BadRequest)
                return@get
            }
            val name = sanitizeFileName(rawPeerName)
            val peerKey = "${LanInbox.deviceName(id)}|$name|$expected"
            val itemId = "peer-" + UUID.nameUUIDFromBytes(peerKey.toByteArray())
            val partFile = File(File(filesDir, "peer_parts"), "$itemId.part")
            var offset = if (partFile.exists()) partFile.length() else 0L
            if (offset > expected) {
                partFile.delete()
                offset = 0L
            }
            LanInbox.touchOffer(id)
            call.respondText(
                JSONObject().put("offset", offset).toString(),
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
            AppPreferences.ensureLoaded(this@registerPeerRoutes)
            // Chunked/resumed uploads carry the full file size in
            // X-Kineto-Expected-Size so the receiver can reject a truncated file.
            val expected = call.request.headers["X-Kineto-Expected-Size"]
                ?.toLongOrNull()
                ?.takeIf { it > 0L }
                ?: call.request.headers[HttpHeaders.ContentLength]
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
            val peerKey = "${LanInbox.deviceName(id)}|$name|$expected"
            val itemId = "peer-" + UUID.nameUUIDFromBytes(peerKey.toByteArray())
            val partDir = File(filesDir, "peer_parts").apply { mkdirs() }
            val partFile = File(partDir, "$itemId.part")
            var currentOffset = if (partFile.exists()) partFile.length() else 0L
            if (expected > 0L && currentOffset > expected) {
                partFile.delete()
                currentOffset = 0L
            }
            val requestedOffset = call.request.headers["X-Kineto-Offset"]
                ?.toLongOrNull()
                ?: call.request.queryParameters["offset"]?.toLongOrNull()
                ?: 0L
            if (requestedOffset != currentOffset) {
                call.response.headers.append("X-Kineto-Offset", currentOffset.toString())
                call.respondText(
                    JSONObject()
                        .put("error", "Resume offset does not match the partial file.")
                        .put("offset", currentOffset)
                        .toString(),
                    contentType = ContentType.Application.Json,
                    status = HttpStatusCode.Conflict
                )
                return@post
            }
            val startOffset = currentOffset
            val existing = TransferQueueRepository.queue.value.firstOrNull { it.id == itemId }
            TransferQueueRepository.upsert(
                (existing ?: QueuedItem(
                    id = itemId,
                    fileName = name,
                    mimeType = NearbyFileStore.mimeFor(name),
                    sizeBytes = expected,
                    contentUri = Uri.EMPTY,
                    source = QueuedItem.SOURCE_PHONE
                )).copy(
                    status = QueuedItem.STATUS_RECEIVING,
                    bytesTransferred = startOffset,
                    error = null,
                    partialPath = partFile.absolutePath,
                    incoming = false,
                    source = QueuedItem.SOURCE_PHONE
                )
            )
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
            var received = startOffset
            var lastReport = 0L
            var lastOfferTouch = 0L
            val receiveDeadline = SystemClock.elapsedRealtime() + PEER_RECEIVE_MAX_MS
            var failureMessage: String? = null
            val savedResult = try {
                val channel = call.receiveChannel()
                val sliceExpected = if (expected > 0L) expected - startOffset else 0L
                val copied = withContext(Dispatchers.IO) {
                    if (sliceExpected == 0L && startOffset > 0L && startOffset == expected) {
                        // Every byte is already in the partial file.
                        0L
                    } else {
                        FileOutputStream(partFile, startOffset > 0L).use { out ->
                            copyChannelUpload(
                                channel = channel,
                                output = out,
                                expectedSize = sliceExpected,
                                transfer = transfer
                            ) { added ->
                                val absolute = startOffset + added
                                val now = SystemClock.elapsedRealtime()
                                if (now > receiveDeadline) {
                                    throw IOException("The upload timed out.")
                                }
                                received = absolute
                                TransferQueueRepository.markProgress(itemId, absolute)
                                reportTransferProgress(transfer, absolute)
                                if (now - lastReport >= PROGRESS_INTERVAL_MS) {
                                    lastReport = now
                                    NearbyTransferManager.reportLanReceive(absolute, correlationId)
                                }
                                if (now - lastOfferTouch >= 1_000L) {
                                    lastOfferTouch = now
                                    LanInbox.touchOffer(id)
                                }
                            }
                        }
                    }
                }
                received = startOffset + copied
                TransferQueueRepository.markProgress(itemId, received)
                NearbyTransferManager.reportLanReceive(received, correlationId)
                withContext(Dispatchers.IO) {
                    NearbyFileStore.save(
                        this@registerPeerRoutes,
                        name,
                        partFile.inputStream(),
                        AppPreferences.skipIdenticalFiles.value,
                        expectedSize = expected,
                        treeUri = AppPreferences.saveTree(this@registerPeerRoutes)
                    )
                }
            } catch (e: Exception) {
                failureMessage = e.message ?: "The upload stopped."
                if (transfer.cancelled) {
                } else {
                    Log.w(TAG, "Wi-Fi upload failed: ${e.message}")
                }
                null
            }
            LanInbox.touchOffer(id)
            val saved = savedResult
            if (saved == null || (saved.uri == null && !saved.skippedAsDuplicate)) {
                val partial = if (partFile.exists()) partFile.length() else startOffset
                TransferQueueRepository.markProgress(itemId, partial)
                TransferQueueRepository.markFailed(
                    itemId,
                    "Stopped at ${partial / (1024 * 1024)} MB. Tap Retry on the sending phone to resume."
                )
                finishTransfer(transfer, false)
                call.response.headers.append("X-Kineto-Offset", partial.toString())
                call.respondText(
                    JSONObject()
                        .put("error", failureMessage ?: "Could not save the file on the phone.")
                        .put("offset", partial)
                        .toString(),
                    contentType = ContentType.Application.Json,
                    status = HttpStatusCode.InternalServerError
                )
                return@post
            }
            if (saved.skippedAsDuplicate) {
                partFile.delete()
                TransferQueueRepository.remove(itemId)
                LanInbox.recordReceivedFile(id, saved.sizeBytes)
                finishTransfer(transfer, !transfer.cancelled)
                call.respondText(
                    JSONObject().put("skipped", saved.duplicateOf ?: name).toString(),
                    ContentType.Application.Json
                )
                return@post
            }
            val uri = saved.uri!!
            partFile.delete()
            LanInbox.recordReceivedFile(id, saved.sizeBytes)
            finishTransfer(transfer, !transfer.cancelled)
            NearbyTransferManager.showMessage("Received $name over Wi-Fi")
            TransferQueueRepository.completePeerReceived(
                id = itemId,
                fileName = name,
                mimeType = NearbyFileStore.mimeFor(name),
                sizeBytes = saved.sizeBytes,
                contentUri = uri
            )
            call.respondText(
                JSONObject().put("saved", name).toString(),
                ContentType.Application.Json
            )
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

    }
}
