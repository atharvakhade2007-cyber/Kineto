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
 * Writes an uploaded stream to Downloads/Kineto (Android 10+) or to the app's
 * external download folder on older releases, where writing public Downloads needs
 * a storage permission.
 */
internal suspend fun KinetoServerService.saveUpload(
    rawName: String,
    expectedSize: Long = 0L,
    requestedDuplicate: String? = null,
    write: suspend (OutputStream) -> Long,
    onPhase: ((String) -> Unit)? = null
): SavedUpload? {
    if (!LanInbox.isSafeIncomingName(rawName)) return null
    val name = sanitizeFileName(rawName)
    val mime = guessMimeType(name)
    // An APK send must never wait on the duplicate prompt or be skipped just
    // because a copy (or the installed package) already exists.
    val isApk = name.endsWith(".apk", ignoreCase = true)
    AppPreferences.ensureLoaded(this)
    val headerChoice = requestedDuplicate?.trim()?.takeIf { it.isNotEmpty() }
        ?.let { DuplicateChoice.parse(it) }
    return try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // Same layout as phone-to-phone receives: Download/Kineto[/Subfolder].
            val relativePath = NearbyFileStore.receiveRelativePath(this, name, mime)
            val initialTaken = allTakenNames(relativePath)
            if (name in initialTaken) {
                val choice = headerChoice ?: try {
                    if (isApk) DuplicateChoice.AUTO_RENAME
                    else DuplicateResolutionCoordinator.resolve(name)
                } catch (e: Exception) {
                    DuplicateChoice.AUTO_RENAME
                }
                when (choice) {
                    DuplicateChoice.SKIP ->
                        return SavedUpload(name, Uri.EMPTY, 0L, skipped = true)
                    DuplicateChoice.OVERWRITE -> {
                        // Delete only after the user chose it; if the provider refuses,
                        // fall back deterministically to auto-rename instead of failing.
                        if (!deleteMediaStoreEntry(relativePath, name)) {
                            Log.w(TAG, "Overwrite refused for $name; auto-renaming")
                        }
                    }
                    DuplicateChoice.AUTO_RENAME -> Unit
                }
            }
            // Pick a unique display name up front (e.g. report.apk -> report (1).apk)
            // from names on disk AND rows in MediaStore, so the provider never has
            // to build a unique file under us during insert or commit.
            var taken = allTakenNames(relativePath)
            var displayName = uniqueDisplayName(name, taken)
            var uri: Uri? = null
            var attempt = 0
            while (uri == null && attempt <= MAX_UPLOAD_NAME_RETRIES) {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                    put(MediaStore.MediaColumns.MIME_TYPE, guessMimeType(displayName))
                    put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                uri = try {
                    contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                } catch (e: Exception) {
                    Log.w(TAG, "Could not insert $displayName (attempt ${attempt + 1})", e)
                    null
                }
                if (uri == null) {
                    taken = taken + displayName
                    displayName = uniqueDisplayName(name, taken)
                    attempt++
                }
            }
            val target = uri ?: return null
            try {
                val written: Long? = withContext(Dispatchers.IO) {
                    contentResolver.openOutputStream(target)?.use { output ->
                        write(output)
                    }
                }
                if (written == null || written <= 0L ||
                    (expectedSize > 0L && written != expectedSize)
                ) {
                    deleteFailedMediaStoreRow(target, relativePath, displayName)
                    return null
                }
                onPhase?.invoke(TransferPhase.COMMITTING)
                // Clear IS_PENDING only after the full body is on disk. Before each
                // commit, re-check disk and MediaStore for the name. If the provider
                // still throws "Failed to build unique file", move to the next free
                // display name in the update values and retry before cleanup.
                var commitName = displayName
                var committed = false
                var commitAttempt = 0
                while (!committed && commitAttempt <= MAX_UPLOAD_NAME_RETRIES) {
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, commitName)
                        put(MediaStore.MediaColumns.IS_PENDING, 0)
                    }
                    try {
                        committed = contentResolver.update(target, values, null, null) > 0
                        if (!committed) {
                            Log.w(TAG, "Commit wrote no row for $commitName")
                            break
                        }
                    } catch (e: IllegalStateException) {
                        Log.w(
                            TAG,
                            "Name collision committing $commitName (attempt ${commitAttempt + 1})",
                            e
                        )
                        // Mark this name as taken and pick the next free one.
                        taken = taken + commitName
                        commitName = uniqueDisplayName(
                            name,
                            allTakenNames(relativePath) + taken
                        )
                        // Some providers keep the old name in the pending row;
                        // remove it from the taken set only if the new candidate is
                        // still blocked, which uniqueDisplayName already avoids.
                        commitAttempt++
                    } catch (e: Exception) {
                        Log.w(TAG, "Could not commit $commitName", e)
                        break
                    }
                }
                if (committed) displayName = commitName
                if (!committed) {
                    deleteFailedMediaStoreRow(target, relativePath, displayName)
                    return null
                }
                // Read back the actual persisted row instead of trusting the write
                // count or requested name; the provider may rename or reject it.
                val persisted = readPersistedMedia(target)
                if (persisted == null || persisted.sizeBytes <= 0L ||
                    (expectedSize > 0L && persisted.sizeBytes != expectedSize)
                ) {
                    deleteFailedMediaStoreRow(target, relativePath, displayName)
                    return null
                }
                SavedUpload(persisted.name, target, persisted.sizeBytes)
            } catch (e: Exception) {
                Log.e(TAG, "Could not save $displayName", e)
                deleteFailedMediaStoreRow(target, relativePath, displayName)
                return null
            }
        } else {
            val baseDir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: filesDir
            val dir = if (AppPreferences.autoOrganizeFiles(this)) {
                File(baseDir, NearbyFileStore.resolveReceiveSubfolder(name, mime))
            } else {
                baseDir
            }
            dir.mkdirs()
            val baseTarget = LanInbox.safeResolveInInbox(dir, name) ?: return null
            var finalFile = baseTarget
            if (finalFile.exists()) {
                val choice = headerChoice ?: try {
                    if (isApk) DuplicateChoice.AUTO_RENAME
                    else DuplicateResolutionCoordinator.resolve(finalFile.name)
                } catch (e: Exception) {
                    DuplicateChoice.AUTO_RENAME
                }
                when (choice) {
                    DuplicateChoice.SKIP ->
                        return SavedUpload(finalFile.name, Uri.EMPTY, 0L, skipped = true)
                    DuplicateChoice.OVERWRITE -> {
                        if (finalFile.delete() && !finalFile.exists()) {
                            // The same name will be written to again below.
                        } else {
                            finalFile = uniqueFile(dir, finalFile.name)
                        }
                    }
                    DuplicateChoice.AUTO_RENAME -> {
                        finalFile = uniqueFile(dir, finalFile.name)
                    }
                }
            }
            // Write to a .part file first, so a dropped transfer leaves no corrupt file.
            val part = File(dir, ".${finalFile.name}.part")
            try {
                val written = withContext(Dispatchers.IO) {
                    part.outputStream().use { output -> write(output) }
                }
                if (written <= 0L) {
                    part.delete()
                    return null
                }
                onPhase?.invoke(TransferPhase.COMMITTING)
                if (!part.renameTo(finalFile)) {
                    part.copyTo(finalFile, overwrite = true)
                    part.delete()
                }
                val persisted = finalFile.length()
                if (persisted <= 0L || persisted != written ||
                    (expectedSize > 0L && persisted != expectedSize)
                ) {
                    part.delete()
                    finalFile.delete()
                    return null
                }
            } catch (e: Exception) {
                part.delete()
                finalFile.delete()
                throw e
            }
            SavedUpload(finalFile.name, Uri.fromFile(finalFile), finalFile.length())
        }
    } catch (e: Exception) {
        Log.e(TAG, "Could not save upload $name", e)
        null
    }
}

/** Display names present on disk in the target folder, plus MediaStore rows. */
internal fun KinetoServerService.allTakenNames(relativePath: String): Set<String> {
    val names = HashSet<String>()
    names.addAll(mediaStoreNames(relativePath))
    names.addAll(diskNames(relativePath))
    return names
}

/** File names physically present under Download/Kineto/... on shared storage. */
internal fun KinetoServerService.diskNames(relativePath: String): Set<String> {
    val names = HashSet<String>()
    try {
        val base = File(Environment.getExternalStorageDirectory(), relativePath.trimEnd('/'))
        base.listFiles()?.forEach { file ->
            if (file.isFile) names.add(file.name)
        }
    } catch (e: Exception) {
        Log.w(TAG, "Could not list $relativePath on disk for duplicate names", e)
    }
    return names
}

/** Case-insensitive first free display name, matching shared-storage behavior. */
internal fun KinetoServerService.uniqueDisplayName(name: String, taken: Set<String>): String {
    val folded = taken.mapTo(HashSet()) { it.trim().lowercase() }
    if (name.lowercase() !in folded) return name
    var index = 1
    while (DuplicateNaming.indexed(name, index).lowercase() in folded) index++
    return DuplicateNaming.indexed(name, index)
}

/** Display names already present in the Downloads/Kineto target folder. */
internal fun KinetoServerService.mediaStoreNames(relativePath: String): Set<String> {
    val taken = HashSet<String>()
    try {
        for (path in arrayOf(relativePath, "$relativePath/")) {
            contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
                "${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
                arrayOf(path),
                null
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val existing = cursor.getString(0)
                    if (!existing.isNullOrBlank()) taken.add(existing)
                }
            }
        }
    } catch (e: Exception) {
        Log.w(TAG, "Could not list $relativePath for duplicate names", e)
    }
    return taken
}

/** Deletes existing rows with [name] in [relativePath]; true when none remain. */
internal fun KinetoServerService.deleteMediaStoreEntry(relativePath: String, name: String): Boolean {
    try {
        for (path in arrayOf(relativePath, "$relativePath/")) {
            contentResolver.delete(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND " +
                    "${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
                arrayOf(name, path)
            )
        }
    } catch (e: Exception) {
        Log.w(TAG, "Could not delete existing entry $name", e)
    }
    return name !in mediaStoreNames(relativePath)
}

internal data class PersistedMedia(val name: String, val sizeBytes: Long)

/**
 * Reads back the DISPLAY_NAME and byte size MediaStore actually persisted after the
 * pending row was committed. Returns null when the provider cannot confirm both, so
 * a failed save is reported instead of a fabricated success.
 */
internal fun KinetoServerService.readPersistedMedia(uri: Uri): PersistedMedia? {
    try {
        contentResolver.query(
            uri,
            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIndex = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                val sizeIndex = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                val actualName = if (nameIndex >= 0 && !cursor.isNull(nameIndex)) {
                    cursor.getString(nameIndex)?.trim().orEmpty()
                } else {
                    ""
                }
                val columnSize = if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                    cursor.getLong(sizeIndex)
                } else {
                    -1L
                }
                val actualSize = if (columnSize > 0L) columnSize else fileSize(uri, -1L)
                if (actualName.isNotEmpty() && actualSize > 0L) {
                    return PersistedMedia(actualName, actualSize)
                }
            }
        }
    } catch (e: Exception) {
        Log.w(TAG, "Could not read back $uri", e)
    }
    return null
}

/**
 * Removes a failed insert's pending row, plus any still-pending row left under the
 * same display name/path if the provider ignored the direct URI delete. Committed
 * user files with the same name are never touched here.
 */
internal fun KinetoServerService.deleteFailedMediaStoreRow(target: Uri?, relativePath: String, displayName: String) {
    val names = linkedSetOf(displayName)
    val paths = linkedSetOf(relativePath, "$relativePath/")
    if (target != null) {
        // MediaStore may have changed DISPLAY_NAME/RELATIVE_PATH during insert. Read
        // the actual row first so the fallback cleanup targets the real pending row.
        runCatching {
            contentResolver.query(
                target,
                arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.RELATIVE_PATH),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIndex = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                    if (nameIndex >= 0 && !cursor.isNull(nameIndex)) {
                        cursor.getString(nameIndex)?.trim()?.takeIf { it.isNotEmpty() }
                            ?.let { names.add(it) }
                    }
                    val pathIndex = cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                    if (pathIndex >= 0 && !cursor.isNull(pathIndex)) {
                        cursor.getString(pathIndex)?.trim()?.takeIf { it.isNotEmpty() }
                            ?.let { actualPath ->
                                paths.add(actualPath)
                                if (!actualPath.endsWith("/")) paths.add("$actualPath/")
                            }
                    }
                }
            }
        }.onFailure { Log.w(TAG, "Could not inspect failed upload row $target", it) }
        runCatching { contentResolver.delete(target, null, null) }
            .onFailure { Log.w(TAG, "Could not delete failed upload row $target", it) }
    }
    runCatching {
        for (name in names) {
            for (path in paths) {
                contentResolver.delete(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND " +
                        "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND " +
                        "${MediaStore.MediaColumns.IS_PENDING} = 1",
                    arrayOf(name, path)
                )
            }
        }
    }.onFailure { Log.w(TAG, "Could not clean pending upload rows for $displayName", it) }
}

internal fun KinetoServerService.availableBytesAt(path: String): Long = try {
    StatFs(path).availableBytes
} catch (e: Exception) {
    Long.MAX_VALUE
}

internal fun KinetoServerService.sanitizeFileName(raw: String): String {
    val cleaned = raw.substringAfterLast('/').substringAfterLast('\\')
        .replace(Regex("[\\r\\n\\t\"\\\\:*?<>|]"), "_")
        .trim()
    val safe = cleaned.ifBlank { "upload" }
    if (safe.length <= 120) return safe
    val dot = safe.lastIndexOf('.')
    val ext = if (dot in 1 until safe.length - 1) safe.substring(dot) else ""
    return safe.substring(0, (120 - ext.length).coerceAtLeast(1)) + ext
}

internal fun KinetoServerService.guessMimeType(name: String): String {
    val ext = name.substringAfterLast('.', "").lowercase()
    return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
        ?: "application/octet-stream"
}

internal fun KinetoServerService.uniqueFile(dir: File, name: String): File {
    var candidate = File(dir, name)
    if (!candidate.exists()) return candidate
    val dot = name.lastIndexOf('.')
    val base = if (dot > 0) name.substring(0, dot) else name
    val ext = if (dot > 0) name.substring(dot) else ""
    var index = 1
    while (candidate.exists()) {
        candidate = File(dir, "$base ($index)$ext")
        index++
    }
    return candidate
}

/** Counts bytes as the upload is saved so the notification can show progress. */
internal class ProgressInputStream(
    input: InputStream,
    private val expectedSize: Long = 0L,
    private val maxBytes: Long = Long.MAX_VALUE,
    private val onBytes: (Long) -> Unit
) : FilterInputStream(input) {
    private var total = 0L

    private fun track(count: Long) {
        total += count
        if (total > maxBytes) {
            throw java.io.IOException("Upload exceeds the size limit")
        }
        if (expectedSize > 0L && total > expectedSize) {
            throw java.io.IOException("Upload is larger than declared")
        }
        onBytes(total)
    }

    override fun read(): Int {
        val byte = super.read()
        if (byte >= 0) track(1L)
        return byte
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val read = super.read(buffer, offset, length)
        if (read > 0) track(read.toLong())
        return read
    }
}

/**
 * Streams Ktor request bytes into [output] with a bounded buffer, a stall timeout
 * and progress callbacks. Fails on empty, short or oversized bodies.
 */
internal suspend fun KinetoServerService.copyChannelUpload(
    channel: ByteReadChannel,
    output: OutputStream,
    expectedSize: Long,
    transfer: ActiveTransfer,
    onBytes: (Long) -> Unit
): Long {
    val buffer = ByteArray(BUFFER_SIZE)
    var total = 0L
    while (true) {
        if (transfer.cancelled) throw IOException("Transfer stopped")
        val read = withTimeoutOrNull(UPLOAD_STALL_TIMEOUT_MS) {
            channel.readAvailable(buffer, 0, buffer.size)
        } ?: throw IOException("The upload timed out.")
        if (read < 0) break
        if (read == 0) {
            if (channel.isClosedForRead) break
            // Suspending on awaitContent() without a timeout could hang forever when
            // the client stalls with an empty body; bound it by the stall timeout.
            withTimeoutOrNull(UPLOAD_STALL_TIMEOUT_MS) { channel.awaitContent() }
                ?: throw IOException("The upload timed out.")
            continue
        }
        total += read
        if (total > MAX_UPLOAD_BYTES) throw IOException("Upload exceeds the size limit")
        if (expectedSize > 0L && total > expectedSize) {
            throw IOException("Upload is larger than declared")
        }
        output.write(buffer, 0, read)
        onBytes(total)
    }
    output.flush()
    if (total <= 0L) throw IOException("Empty upload")
    if (expectedSize > 0L && total != expectedSize) {
        throw IOException("Incomplete upload: $total of $expectedSize bytes")
    }
    return total
}

/**
 * Copies an upload and fails on empty, short or oversized bodies. Returns the
 * exact number of bytes written.
 */
internal fun KinetoServerService.copyUpload(
    input: InputStream,
    output: OutputStream,
    expectedSize: Long,
    transfer: ActiveTransfer? = null
): Long {
    val buffer = ByteArray(BUFFER_SIZE)
    var total = 0L
    while (true) {
        if (transfer?.cancelled == true) {
            throw java.io.IOException("Transfer stopped")
        }
        val read = input.read(buffer)
        if (read < 0) break
        if (read == 0) continue
        total += read
        if (expectedSize > 0L && total > expectedSize) {
            throw java.io.IOException("Upload is larger than declared")
        }
        output.write(buffer, 0, read)
    }
    output.flush()
    if (total <= 0L) {
        throw java.io.IOException("Empty upload")
    }
    if (expectedSize > 0L && total != expectedSize) {
        throw java.io.IOException("Incomplete upload: $total of $expectedSize bytes")
    }
    return total
}
