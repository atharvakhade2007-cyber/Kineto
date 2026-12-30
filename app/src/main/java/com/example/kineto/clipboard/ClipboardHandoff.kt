package com.example.kineto.clipboard

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import com.example.kineto.nearby.NearbyFileStore
import com.example.kineto.prefs.AppPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import com.example.kineto.network.CleartextPolicy
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.security.MessageDigest

/** What [ClipboardHandoff.capture] found on the clipboard. */
enum class CaptureResult { NEW, UNCHANGED, EMPTY, SKIPPED, UNAVAILABLE }

/** Where the current shared text came from. */
enum class ClipboardSource { PHONE, PC, NONE }

/** Whether shared clipboard text is empty, ordinary text/code, or an HTTP(S) link. */
enum class ClipboardKind { NONE, TEXT, LINK }

/** A file downloaded from a link shared through the clipboard. */
data class SavedLinkFile(
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val uri: Uri
)

/**
 * The one clipboard value the phone and the PC share.
 *
 * [version] goes up on every change, so the browser can tell a new value from the one it
 * already shows. [updatedAtMillis] is used for the "just now" label on both sides.
 */
data class ClipboardState(
    val text: String = "",
    val source: ClipboardSource = ClipboardSource.NONE,
    val updatedAtMillis: Long = 0L,
    val version: Long = 0L
)

/**
 * Holds the text shared between the phone and the PC page.
 *
 * The text lives in memory only: no disk, no log, no cloud. It is cleared when the
 * server stops, when the PIN changes, and when either side asks to clear it.
 */
object ClipboardHandoff {

    /** The PC page can send a longer note; 256 KB is enough and keeps memory small. */
    const val MAX_CHARS = 256 * 1024

    /**
     * Opt-in gate for PC clipboard push/pull. The server also requires a valid session
     * token on every clipboard route; this flag is the second, explicit switch.
     */
    fun isEnabledForPc(context: Context): Boolean =
        AppPreferences.pcClipboardSyncEnabled(context)

    /** Extensions that point at a downloadable file or image, not just a web page. */
    private val DOWNLOADABLE_EXTENSIONS = setOf(
        "png", "jpg", "jpeg", "gif", "webp", "bmp", "svg", "heic", "heif", "avif", "ico",
        "tif", "tiff", "mp4", "mov", "webm", "mkv", "avi", "m4v", "3gp",
        "mp3", "m4a", "wav", "flac", "ogg", "oga", "opus", "aac",
        "pdf", "zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "iso",
        "apk", "exe", "msi", "dmg", "deb", "rpm",
        "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp",
        "txt", "md", "csv", "json", "xml", "epub", "mobi", "ics", "vcf",
        "mpg", "mpeg", "wmv", "flv", "psd", "ai", "eps", "ttf", "otf", "woff", "woff2"
    )

    /** Hosts whose media links are direct files even when the path has no extension. */
    private val DIRECT_MEDIA_HOSTS = setOf(
        "i.imgur.com", "imgur.com", "images.unsplash.com", "media.tenor.com",
        "i.redd.it", "pbs.twimg.com", "cdn.discordapp.com", "media.giphy.com"
    )

    private val _state = MutableStateFlow(ClipboardState())
    val state: StateFlow<ClipboardState> = _state.asStateFlow()

    /** Hash of the last captured text, so the same text is not sent twice. */
    @Volatile
    private var lastHash: String = ""

    /**
     * Reads the clipboard once. [explicit] is a user tap: it also accepts text another
     * app marked as sensitive. Automatic reads skip such text.
     */
    fun capture(context: Context, explicit: Boolean): CaptureResult {
        val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return CaptureResult.UNAVAILABLE
        val clip = try {
            manager.primaryClip
        } catch (e: SecurityException) {
            return CaptureResult.UNAVAILABLE
        } ?: return CaptureResult.EMPTY
        if (clip.itemCount == 0) return CaptureResult.EMPTY
        if (!explicit && isSensitive(clip.description)) return CaptureResult.SKIPPED

        val raw = clipText(context, clip) ?: return CaptureResult.EMPTY
        val hash = sha256(raw)
        if (hash == lastHash) return CaptureResult.UNCHANGED

        lastHash = hash
        updateFromPhone(raw)
        return CaptureResult.NEW
    }

    /** Reads the clipboard for the Paste button, without sharing it yet. */
    fun readClipboard(context: Context, explicit: Boolean = true): String? {
        val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return null
        val clip = try {
            manager.primaryClip
        } catch (e: SecurityException) {
            return null
        } ?: return null
        if (clip.itemCount == 0) return null
        if (!explicit && isSensitive(clip.description)) return null
        return clipText(context, clip)
    }

    /** Stores text the user typed or copied on the phone, for the PC page. */
    fun updateFromPhone(text: String): Boolean {
        val value = text.take(MAX_CHARS)
        if (value.isBlank()) return false
        if (value == _state.value.text && _state.value.source == ClipboardSource.PHONE) {
            return false
        }
        lastHash = sha256(value)
        _state.value = ClipboardState(
            text = value,
            source = ClipboardSource.PHONE,
            updatedAtMillis = System.currentTimeMillis(),
            version = _state.value.version + 1
        )
        return true
    }

    /**
     * Stores text from the PC and writes it to the phone clipboard at once. A running
     * foreground service may call [ClipboardManager.setPrimaryClip], so the user can
     * paste the text in any app without opening Kineto.
     */
    fun updateFromPc(text: String, context: Context) {
        val value = text.take(MAX_CHARS)
        if (value.isBlank()) return
        // The value came from outside, so the capture watchdog must not echo it back.
        lastHash = sha256(value)
        _state.value = ClipboardState(
            text = value,
            source = ClipboardSource.PC,
            updatedAtMillis = System.currentTimeMillis(),
            version = _state.value.version + 1
        )
        copyToPhone(context, value)
    }

    /** Writes [text] to the Android clipboard. Safe to call from any thread. */
    fun copyToPhone(context: Context, text: String) {
        if (text.isBlank()) return
        val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return
        // The clipboard API is happiest on the main thread.
        Handler(Looper.getMainLooper()).post {
            runCatching {
                manager.setPrimaryClip(ClipData.newPlainText("Kineto", text))
            }
        }
    }

    /** Drops the shared text and forgets the last hash, so it can be sent again. */
    fun clear() {
        lastHash = ""
        _state.value = ClipboardState(version = _state.value.version + 1)
    }

    /** Clears both the shared in-memory text and the phone clipboard itself. */
    fun clearForIncognito(context: Context) {
        clear()
        val app = context.applicationContext
        Handler(Looper.getMainLooper()).post {
            val manager = app.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                ?: return@post
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    manager.clearPrimaryClip()
                } else {
                    manager.setPrimaryClip(ClipData.newPlainText("", ""))
                }
            }
        }
    }

    /** Classifies shared text so both the phone and the PC page can offer smart actions. */
    fun kindOf(text: String): ClipboardKind = when {
        text.isBlank() -> ClipboardKind.NONE
        normalizeLink(text) != null -> ClipboardKind.LINK
        else -> ClipboardKind.TEXT
    }

    /**
     * Returns the trimmed HTTP/HTTPS URL when [raw] is one single link, or null for
     * ordinary text, code snippets and anything with whitespace in the middle.
     */
    fun normalizeLink(raw: String): String? {
        val value = raw.trim()
        if (value.isEmpty() || value.length > 2048) return null
        if (value.any { it.isWhitespace() }) return null
        val uri = runCatching { Uri.parse(value) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.trim().orEmpty()
        if (host.isEmpty() || host.any { it.isWhitespace() }) return null
        return value
    }

    /** True when [raw] is an HTTP(S) link that looks like a direct file or image. */
    fun isDownloadableLink(raw: String): Boolean {
        val value = normalizeLink(raw) ?: return false
        val uri = runCatching { Uri.parse(value) }.getOrNull() ?: return false
        val host = uri.host?.lowercase().orEmpty()
        if (host in DIRECT_MEDIA_HOSTS) return true
        val segment = uri.path.orEmpty().substringAfterLast('/').lowercase()
        val dot = segment.lastIndexOf('.')
        if (dot > 0 && dot < segment.length - 1) {
            val extension = segment.substring(dot + 1)
            if (extension in DOWNLOADABLE_EXTENSIONS) return true
        }
        // Query links such as ?file=photo.png or ?filename=report.pdf.
        val query = uri.query.orEmpty().lowercase()
        if (query.isNotEmpty()) {
            query.split('&').forEach { pair ->
                val key = pair.substringBefore('=')
                val rawValue = pair.substringAfter('=', "")
                if (key in setOf("file", "filename", "download", "name", "format")) {
                    val ext = rawValue.substringAfterLast('.', "")
                    if (ext in DOWNLOADABLE_EXTENSIONS) return true
                }
            }
        }
        return false
    }

    /**
     * Downloads an HTTP(S) link shared through the clipboard into Downloads/Kineto
     * (or the user's chosen folder), following redirects. Runs on an IO thread.
     */
    suspend fun saveLink(context: Context, rawUrl: String): Result<SavedLinkFile> =
        withContext(Dispatchers.IO) {
            val appContext = context.applicationContext
            try {
                val value = normalizeLink(rawUrl)
                    ?: throw IllegalArgumentException("That is not a valid http or https link.")
                val connection = openDownload(value)
                try {
                    val responseMime = connection.contentType
                        ?.substringBefore(';')
                        ?.trim()
                        ?.lowercase()
                        ?.takeIf { it.contains('/') }
                        ?: "application/octet-stream"
                    val headerName = fileNameFromDisposition(
                        connection.getHeaderField("Content-Disposition")
                    )
                    var displayName = sanitizeDownloadName(
                        headerName ?: fileNameFromUrl(value) ?: "download"
                    )
                    if (!displayName.contains('.') && responseMime != "application/octet-stream") {
                        val extension = MimeTypeMap.getSingleton()
                            .getExtensionFromMimeType(responseMime)
                        if (!extension.isNullOrBlank()) displayName = "$displayName.$extension"
                    }
                    val input = connection.inputStream ?: throw IOException("No file data returned")
                    val declaredSize = connection.contentLengthLong.takeIf { it > 0L } ?: 0L
                    val saved = NearbyFileStore.save(
                        context = appContext,
                        rawName = displayName,
                        input = input,
                        skipIdentical = false,
                        expectedSize = declaredSize,
                        treeUri = AppPreferences.saveTree(appContext)
                    )
                    val uri = saved.uri ?: throw IOException("Could not save the file")
                    val actualName = displayNameOf(appContext, uri) ?: displayName
                    val mime = if (responseMime != "application/octet-stream") {
                        responseMime
                    } else {
                        NearbyFileStore.mimeFor(actualName)
                    }
                    Result.success(
                        SavedLinkFile(
                            fileName = actualName,
                            mimeType = mime,
                            sizeBytes = saved.sizeBytes,
                            uri = uri
                        )
                    )
                } finally {
                    runCatching { connection.disconnect() }
                }
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    private fun openDownload(rawUrl: String): HttpURLConnection {
        var current = URL(rawUrl)
        var redirects = 0
        while (true) {
            if (!CleartextPolicy.allows(current)) {
                throw IOException("HTTP is only allowed on the local network")
            }
            val connection = (current.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", "Kineto")
                setRequestProperty("Accept", "*/*")
            }
            val code = try {
                connection.responseCode
            } catch (e: IOException) {
                runCatching { connection.disconnect() }
                throw e
            }
            if (code in 300..399) {
                val location = connection.getHeaderField("Location")
                runCatching { connection.disconnect() }
                if (location.isNullOrBlank() || redirects >= 5) {
                    throw IOException("HTTP $code")
                }
                val next = runCatching { URL(current, location) }.getOrNull()
                    ?: throw IOException("Bad redirect")
                val scheme = next.protocol.lowercase()
                if (scheme != "http" && scheme != "https") {
                    throw IOException("Unsupported redirect")
                }
                current = next
                redirects++
                continue
            }
            if (code !in 200..299) {
                runCatching { connection.disconnect() }
                throw IOException("HTTP $code")
            }
            return connection
        }
    }

    private fun fileNameFromDisposition(header: String?): String? {
        if (header.isNullOrBlank()) return null
        val encoded = Regex("filename\\*\\s*=\\s*(?:UTF-8|utf-8)''([^;]+)")
            .find(header)?.groupValues?.getOrNull(1)?.trim()
        if (!encoded.isNullOrBlank()) {
            return runCatching { URLDecoder.decode(encoded, "UTF-8") }.getOrNull()
        }
        val quoted = Regex("filename\\s*=\\s*\"([^\"]+)\"")
            .find(header)?.groupValues?.getOrNull(1)?.trim()
        if (!quoted.isNullOrBlank()) return quoted
        return Regex("filename\\s*=\\s*([^;\\s]+)")
            .find(header)?.groupValues?.getOrNull(1)?.trim()
    }

    private fun fileNameFromUrl(rawUrl: String): String? {
        val uri = runCatching { Uri.parse(rawUrl) }.getOrNull() ?: return null
        val segment = uri.path.orEmpty().substringAfterLast('/')
        if (segment.isBlank()) return null
        return runCatching {
            URLDecoder.decode(segment.replace("+", "%2B"), "UTF-8")
        }.getOrDefault(segment)
    }

    private fun sanitizeDownloadName(raw: String): String {
        val cleaned = raw.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[\\r\\n\\t\"\\\\:*?<>|]"), "_")
            .trim()
        val safe = cleaned.ifBlank { "download" }
        if (safe.length <= 120) return safe
        val dot = safe.lastIndexOf('.')
        val extension = if (dot in 1 until safe.length - 1) safe.substring(dot) else ""
        return safe.substring(0, (120 - extension.length).coerceAtLeast(1)) + extension
    }

    private fun displayNameOf(context: Context, uri: Uri): String? = try {
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0 && !cursor.isNull(index)) cursor.getString(index) else null
            } else {
                null
            }
        }
    } catch (e: SecurityException) {
        null
    }

    private fun clipText(context: Context, clip: ClipData): String? =
        (0 until clip.itemCount)
            .mapNotNull { index -> clip.getItemAt(index).coerceToText(context)?.toString() }
            .firstOrNull { it.isNotBlank() }

    /** Android 13+ marks passwords and other private text; automatic reads skip it. */
    private fun isSensitive(description: ClipDescription?): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        return description?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true
    }

    private fun sha256(value: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
