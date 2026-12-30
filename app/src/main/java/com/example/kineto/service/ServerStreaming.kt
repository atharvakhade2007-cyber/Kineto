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

/** Minimal JSON encoder so we do not need a serialization plugin. */
internal fun KinetoServerService.jsonFor(items: List<QueuedItem>): String {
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
        // Status is the stored state only: reaching 100% bytes is never promoted to
        // COMPLETED before the save/commit step actually succeeds.
        val status = item.status
        val phase = TransferPhase.of(status) ?: ""
        val error = item.error.orEmpty()
        "{" +
            "\"id\":\"${escape(item.id)}\"," +
            "\"fileName\":\"${escape(item.fileName)}\"," +
            "\"mimeType\":\"${escape(item.mimeType)}\"," +
            "\"sizeBytes\":${item.sizeBytes}," +
            "\"totalBytes\":${item.sizeBytes}," +
            "\"status\":\"${escape(status)}\"," +
            "\"phase\":\"${escape(phase)}\"," +
            "\"error\":\"${escape(error)}\"," +
            "\"bytesTransferred\":${item.bytesTransferred}," +
            "\"bytesSent\":${item.bytesTransferred}," +
            "\"speedBps\":${item.speedBps}," +
            "\"etaSeconds\":${item.etaSeconds}," +
            "\"shared\":${item.shared}," +
            "\"pcSent\":${item.pcSent}," +
            "\"phoneSent\":${item.phoneSent}," +
            "\"incoming\":${item.incoming}" +
            "}"
    }
    return "{\"count\":${items.size},\"items\":[$entries]}"
}

/**
 * Exact byte size of a shared file, or [fallback] when every provider query fails.
 * The provider readback always wins over the fallback so a truncated write cannot
 * masquerade as the expected size.
 */
internal fun KinetoServerService.fileSize(uri: Uri, fallback: Long): Long {
    try {
        contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (index >= 0 && !cursor.isNull(index)) {
                        val size = cursor.getLong(index)
                        if (size >= 0L) return size
                    }
                }
            }
    } catch (e: IOException) {
        Log.w(TAG, "Could not read the size of $uri", e)
    } catch (e: SecurityException) {
        Log.w(TAG, "Could not read the size of $uri", e)
    }
    try {
        contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
            ?.takeIf { it >= 0L }?.let { return it }
    } catch (e: IOException) {
        // Fall through to the caller's fallback.
    } catch (e: SecurityException) {
        // Fall through to the caller's fallback.
    }
    return fallback.coerceAtLeast(0L)
}

/**
 * Opens [uri] at byte [start]. A seekable file descriptor is positioned directly
 * (including any provider base offset) so a far range request never reads earlier
 * bytes. If the provider cannot seek, only [start] == 0 may fall back to a stream
 * from the beginning; nonzero ranges fail cleanly instead of reading from byte 0.
 */
internal fun KinetoServerService.openRangeStream(uri: Uri, start: Long): InputStream? {
    if (start < 0L) return null
    val direct = try {
        val afd = contentResolver.openAssetFileDescriptor(uri, "r")
        if (afd == null) {
            Log.w(TAG, "No file descriptor for $uri at offset $start")
            null
        } else {
            val position = ByteRange.seekOffset(afd.startOffset, start)
            if (position == null) {
                runCatching { afd.close() }
                Log.w(TAG, "Invalid seek offset ${afd.startOffset}+$start for $uri")
                null
            } else {
                val fileStream = try {
                    FileInputStream(afd.fileDescriptor).also { input ->
                        if (position > 0L) input.channel.position(position)
                    }
                } catch (e: IOException) {
                    runCatching { afd.close() }
                    Log.w(TAG, "Could not seek $uri to byte $position", e)
                    null
                }
                if (fileStream == null) {
                    null
                } else {
                    object : FilterInputStream(fileStream) {
                        override fun close() {
                            runCatching { super.close() }
                            runCatching { afd.close() }
                        }
                    }
                }
            }
        }
    } catch (e: IOException) {
        Log.w(TAG, "Could not open $uri at offset $start", e)
        null
    } catch (e: SecurityException) {
        Log.w(TAG, "Could not open $uri at offset $start", e)
        null
    }
    if (direct != null) return direct
    if (start > 0L) {
        Log.w(TAG, "Provider cannot seek $uri to byte $start; refusing to read from byte 0")
        return null
    }
    return try {
        contentResolver.openInputStream(uri)
    } catch (e: IOException) {
        Log.w(TAG, "Could not open $uri at byte 0", e)
        null
    } catch (e: SecurityException) {
        Log.w(TAG, "Could not open $uri at byte 0", e)
        null
    }
}

/** A real media type, so the browser knows how to play the file. */
internal fun KinetoServerService.streamMimeType(item: QueuedItem): String {
    val declared = item.mimeType
    if (declared.isNotBlank() && declared != "*/*" && !declared.endsWith("/*")) {
        return declared
    }
    val extension = item.fileName.substringAfterLast('.', "").lowercase()
    return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
        ?: "application/octet-stream"
}

internal fun KinetoServerService.headerSafeName(name: String): String =
    name.replace("\"", "_").replace("\r", " ").replace("\n", " ").ifBlank { "file" }
