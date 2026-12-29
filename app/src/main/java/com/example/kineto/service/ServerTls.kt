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
import com.example.kineto.service.KinetoServerService.Companion.LEGACY_KEY_PASSWORD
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
 * Loads the certificate that matches the current addresses, or makes a new one.
 * Returns true when the SSL context is ready.
 */
internal fun KinetoServerService.ensureCertificate(): Boolean {
    return try {
        val addresses = localAddresses()
        val existing = loadKeyStore()
        val store = if (existing != null && certificateCovers(existing, addresses)) {
            existing
        } else {
            createKeyStore(addresses)
        }
        val previousFingerprint = AppPreferences.certFingerprint.value
        val regenerated = existing == null || store !== existing
        keyStore = store
        sslContext = createSslContext(store)
        certificateFingerprint = fingerprintFor(store, CERT_ALIAS)
        if (regenerated && previousFingerprint.isNotBlank() &&
            previousFingerprint != certificateFingerprint
        ) {
            AppPreferences.setCertRotatedNotice(this, true)
        }
        AppPreferences.setCertFingerprint(this, certificateFingerprint.orEmpty())
        true
    } catch (e: Exception) {
        Log.e(TAG, "Could not prepare the HTTPS certificate", e)
        false
    }
}

/** Reads the stored keystore, or null when there is none yet. */
internal fun KinetoServerService.loadKeyStore(): KeyStore? {
    val keyFile = File(filesDir, KEY_FILE)
    if (!keyFile.exists()) return null
    val password = AppPreferences.keystorePassword(this)
    return try {
        val store = openKeyStore(keyFile, password) ?: run {
            // Key files from older versions used a password written in the source code.
            // Open such a file once, then save it again with the per-install password.
            val legacy = openKeyStore(keyFile, LEGACY_KEY_PASSWORD) ?: return null
            keyFile.outputStream().use { legacy.store(it, password.toCharArray()) }
            Log.i(TAG, "Moved the HTTPS key file to the per-install password")
            legacy
        }
        if (store.getCertificate(CERT_ALIAS) == null) null else store
    } catch (e: Exception) {
        Log.w(TAG, "Could not read the stored HTTPS certificate", e)
        null
    }
}

/** Opens the key file with [password], or returns null when it does not open. */
internal fun KinetoServerService.openKeyStore(keyFile: File, password: String): KeyStore? {
    return try {
        KeyStore.getInstance("PKCS12").also { store ->
            keyFile.inputStream().use { store.load(it, password.toCharArray()) }
        }
    } catch (e: Exception) {
        null
    }
}

/** True when the stored certificate lists every address and is still valid. */
internal fun KinetoServerService.certificateCovers(store: KeyStore, addresses: List<String>): Boolean {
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
internal fun KinetoServerService.createKeyStore(addresses: List<String>): KeyStore {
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

    val password = AppPreferences.keystorePassword(this)
    val store = KeyStore.getInstance("PKCS12")
    store.load(null, null)
    store.setKeyEntry(
        CERT_ALIAS,
        keyPair.private,
        password.toCharArray(),
        arrayOf(certificate)
    )
    val keyFile = File(filesDir, KEY_FILE)
    keyFile.outputStream().use { store.store(it, password.toCharArray()) }
    return store
}

/** Every IPv4 address the PC could use to reach this phone. */
internal fun KinetoServerService.localAddresses(): List<String> {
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

internal fun KinetoServerService.createSslContext(keyStore: KeyStore): SSLContext {
    val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
    kmf.init(keyStore, AppPreferences.keystorePassword(this).toCharArray())
    val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
    tmf.init(keyStore)
    return SSLContext.getInstance("TLS")
        .apply { init(kmf.keyManagers, tmf.trustManagers, null) }
}

internal fun KinetoServerService.fingerprintFor(keyStore: KeyStore, alias: String): String {
    val certificate = keyStore.getCertificate(alias) ?: return ""
    return try {
        LocalCertificate.sha256Fingerprint(certificate.encoded)
    } catch (e: Exception) {
        Log.w(TAG, "Could not hash the certificate", e)
        ""
    }
}
