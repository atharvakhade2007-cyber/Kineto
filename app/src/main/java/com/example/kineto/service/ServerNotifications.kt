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

internal fun KinetoServerService.buildNotification(): Notification {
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
    if (pcOn) {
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

    if (!pcOn) {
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
        val https = AppPreferences.useHttpsFor(this) && tlsRelay != null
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

/**
 * Alert-channel notification for a single transfer. It uses its own ID/channel so
 * foreground server updates and terminal results never overwrite each other.
 */
internal fun KinetoServerService.buildTransferNotification(transfer: ActiveTransfer): Notification {
    val openApp = PendingIntent.getActivity(
        this,
        10,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
    val stopTransferIntent = PendingIntent.getService(
        this,
        transfer.notificationKey.hashCode(),
        Intent(this, KinetoServerService::class.java)
            .setAction(ACTION_STOP_TRANSFER)
            .putExtra(EXTRA_TRANSFER_KEY, transfer.notificationKey),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
    val running = !transfer.completed && !transfer.failed
    val builder = NotificationCompat.Builder(
        this,
        ReceiverNotifications.Slot.SERVER_ALERT.channelId
    )
        .setSmallIcon(com.example.kineto.R.drawable.ic_stat_kineto)
        .setColor(0xFFFFFFFF.toInt())
        .setOngoing(running)
        .setAutoCancel(!running)
        .setOnlyAlertOnce(true)
        .setSilent(running)
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setContentIntent(openApp)
    if (running) {
        builder.addAction(
            android.R.drawable.ic_menu_close_clear_cancel,
            "Cancel",
            stopTransferIntent
        )
    }
    val percent = if (transfer.totalBytes > 0L) {
        ((transfer.bytes * 100L) / transfer.totalBytes).toInt().coerceIn(0, 100)
    } else {
        0
    }
    val peerName = transfer.senderName.trim().ifBlank { "Kineto phone" }
    val title = when {
        transfer.skipped -> "File skipped"
        transfer.failed && transfer.cancelled ->
            if (transfer.previewOnly) "Preview cancelled" else "Transfer cancelled"
        transfer.failed -> if (transfer.previewOnly) "Preview failed" else "Transfer failed"
        transfer.completed ->
            if (transfer.previewOnly) {
                "Preview finished"
            } else if (transfer.outgoing) {
                "File sent to PC"
            } else if (transfer.peerReceive) {
                "File received from $peerName"
            } else {
                "File received from PC"
            }

        transfer.phase == TransferPhase.SAVING -> "Saving on phone"
        transfer.phase == TransferPhase.COMMITTING -> "Finishing on phone"
        transfer.previewOnly -> "Streaming preview to phone"
        transfer.outgoing -> "Sending to PC"
        transfer.peerReceive -> "Receiving from $peerName"
        else -> "Receiving from PC"
    }
    val text = when {
        transfer.skipped -> "${transfer.name} · already exists; not overwritten"
        transfer.failed -> {
            val reason = transfer.error?.takeIf { it.isNotBlank() }
            if (reason != null) "${transfer.name} · $reason" else "${transfer.name} · tap to open Kineto"
        }
        transfer.completed ->
            if (transfer.previewOnly) {
                "${transfer.name} · streamed to phone (not saved)"
            } else if (transfer.outgoing) {
                "${transfer.name} · saved on your PC"
            } else {
                "${transfer.name} · saved to Downloads/Kineto"
            }

        transfer.phase == TransferPhase.SAVING -> "${transfer.name} · writing to Downloads"
        transfer.phase == TransferPhase.COMMITTING -> "${transfer.name} · finishing storage"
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
        transfer.totalBytes <= 0L || !running -> builder.setProgress(0, 0, running)
        else -> builder.setProgress(100, percent, false)
    }
    val publicVersion = NotificationCompat.Builder(
        this,
        ReceiverNotifications.Slot.SERVER_ALERT.channelId
    )
        .setSmallIcon(com.example.kineto.R.drawable.ic_stat_kineto)
        .setColor(0xFFFFFFFF.toInt())
        .setContentTitle("Kineto transfer")
        .setContentText("Open Kineto to see the transfer details.")
        .setOngoing(running)
        .setSilent(running)
        .build()
    builder.setPublicVersion(publicVersion)
    return builder.build()
}
