package com.example.kineto.nearby

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import android.webkit.MimeTypeMap
import com.example.kineto.prefs.AppPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/**
 * Writes a received stream into the shared Downloads/Kineto folder.
 *
 * Android 10+ uses MediaStore (no storage permission needed); older releases fall back
 * to the app's external downloads directory, which the app can always write to.
 *
 * Every saved file is fingerprinted (size + SHA-256) while it streams to disk, so a
 * byte-for-byte repeat of a file this phone already received can be skipped instead of
 * littering Downloads with `photo (1).png`, `photo (2).png`…
 */
object NearbyFileStore {

    private const val TAG = "NearbyFileStore"
    private const val BUFFER_SIZE = 1024 * 1024
    private const val MAX_NAME_LENGTH = 120
    private const val MAX_NAME_RETRIES = 20
    private const val INDEX_FILE = "received_index.json"
    private const val INDEX_LIMIT = 300
    private const val BASE_FOLDER = "Kineto"

    private val PHOTO_EXTENSIONS = setOf(
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "avif", "tif", "tiff",
        "raw", "dng", "svg"
    )
    private val VIDEO_EXTENSIONS = setOf(
        "mp4", "mkv", "mov", "avi", "webm", "m4v", "3gp", "wmv", "flv", "mpeg", "mpg", "ts"
    )
    private val AUDIO_EXTENSIONS = setOf(
        "mp3", "wav", "m4a", "aac", "flac", "ogg", "oga", "opus", "wma", "amr", "mid", "midi"
    )
    private val ARCHIVE_EXTENSIONS = setOf(
        "zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "zst", "iso", "cab", "jar"
    )
    private val DOCUMENT_EXTENSIONS = setOf(
        "pdf", "doc", "docx", "odt", "rtf", "txt", "md", "markdown", "csv", "tsv", "xls",
        "xlsx", "ods", "ppt", "pptx", "odp", "epub", "mobi", "json", "xml", "html", "htm",
        "log", "yaml", "yml", "ini", "conf", "srt", "vtt", "tex"
    )

    /**
     * The subfolder of Download/Kineto that a file belongs in when auto-organize is on.
     * Shared by phone-to-phone receives and PC browser uploads so both sort the same way.
     */
    fun resolveReceiveSubfolder(fileName: String, mimeType: String): String {
        val name = fileName.trim().lowercase()
        val ext = name.substringAfterLast('.', "")
        val mime = mimeType.trim().lowercase()
        return when {
            ext == "apk" || mime == "application/vnd.android.package-archive" ||
                mime == "application/vnd.android.package-archive+zip" -> "APKs"
            mime.startsWith("image/") || ext in PHOTO_EXTENSIONS -> "Photos"
            mime.startsWith("video/") || ext in VIDEO_EXTENSIONS -> "Videos"
            mime.startsWith("audio/") || ext in AUDIO_EXTENSIONS -> "Audio"
            mime == "application/zip" || mime == "application/x-zip-compressed" ||
                mime == "application/x-rar-compressed" || mime == "application/x-7z-compressed" ||
                mime == "application/x-tar" || mime == "application/gzip" ||
                mime == "application/x-gzip" || mime == "application/x-bzip2" ||
                mime == "application/x-xz" || mime == "application/vnd.rar" ||
                ext in ARCHIVE_EXTENSIONS -> "Archives"
            mime.startsWith("text/") || mime == "application/pdf" ||
                mime == "application/rtf" || mime == "application/json" ||
                mime == "application/xml" || ext in DOCUMENT_EXTENSIONS ||
                mime.startsWith("application/msword") ||
                mime.startsWith("application/vnd.ms-") ||
                mime.startsWith("application/vnd.openxmlformats-officedocument.") ||
                mime.startsWith("application/vnd.oasis.opendocument.") -> "Documents"
            else -> "Other"
        }
    }

    /** Video detection shared with the PC page and the incoming-video prompt. */
    fun isVideoLike(fileName: String, mimeType: String = ""): Boolean =
        com.example.kineto.transfer.VideoRules.isVideoLike(fileName, mimeType)

    /** Relative folder under Downloads for [name]: Kineto[/Subfolder] when organizing. */
    fun receiveRelativePath(context: Context, name: String, mimeType: String): String {
        val base = Environment.DIRECTORY_DOWNLOADS + "/" + BASE_FOLDER
        return if (AppPreferences.autoOrganizeFiles(context)) {
            base + "/" + resolveReceiveSubfolder(name, mimeType)
        } else {
            base
        }
    }

    /** Outcome of a save: a saved URI, or the name of the identical file already here. */
    class SaveResult(
        val uri: Uri?,
        val duplicateOf: String? = null,
        val sizeBytes: Long = 0L
    ) {
        val skippedAsDuplicate: Boolean get() = uri == null && duplicateOf != null
    }

    private class IndexEntry(val name: String, val size: Long, val sha: String)

    /**
     * Saves [input] under [rawName]. When [skipIdentical] is set and the stream matches a
     * file this phone already received, nothing is written and the existing name is
     * returned in [SaveResult.duplicateOf].
     */
    fun save(
        context: Context,
        rawName: String,
        input: InputStream,
        skipIdentical: Boolean = false,
        expectedSize: Long = 0L,
        treeUri: Uri? = null
    ): SaveResult {
        val name = sanitize(rawName)
        // The hash only exists to spot an identical copy, so it is not computed when the
        // user turned that check off. [expectedSize] lets a known length skip the index
        // scan entirely when no received file has that size.
        val needHash = skipIdentical
        val knownSize = needHash && expectedSize > 0L &&
            readIndex(context).any { it.size == expectedSize }
        val subfolder = if (treeUri == null && AppPreferences.autoOrganizeFiles(context)) {
            resolveReceiveSubfolder(name, mimeFor(name))
        } else {
            null
        }
        return try {
            when {
                treeUri != null -> saveToTree(context, treeUri, name, input, needHash, knownSize, expectedSize)
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                    saveToMediaStore(
                        context, name, input, needHash, knownSize, expectedSize, subfolder
                    )
                else -> saveToAppFolder(
                    context, name, input, needHash, knownSize, expectedSize, subfolder
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Could not save $name", e)
            SaveResult(null)
        }
    }

    fun mimeFor(name: String): String {
        val extension = name.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
            ?: "application/octet-stream"
    }

    private fun saveToMediaStore(
        context: Context,
        name: String,
        input: InputStream,
        needHash: Boolean,
        knownSize: Boolean,
        expectedSize: Long,
        subfolder: String?
    ): SaveResult {
        val resolver = context.contentResolver
        val relativePath = buildString {
            append(Environment.DIRECTORY_DOWNLOADS).append('/').append(BASE_FOLDER)
            if (!subfolder.isNullOrBlank()) append('/').append(subfolder)
        }
        // Pick the first free "name (n).ext" in the target folder up front, then keep
        // the insert retry as a safety net for providers that still report a clash.
        val firstChoice = uniqueMediaStoreName(resolver, relativePath, name)
        val usedNames = HashSet<String>()
        var nextIndex = 1
        var uri: Uri? = null
        var attempt = 0
        while (uri == null && attempt <= MAX_NAME_RETRIES) {
            // Never retry a name that already failed; pick a fresh free candidate.
            val displayName = if (attempt == 0) firstChoice else {
                var candidate = indexedName(name, nextIndex++)
                while (!usedNames.add(candidate)) candidate = indexedName(name, nextIndex++)
                candidate
            }
            usedNames.add(displayName)
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeFor(displayName))
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            uri = try {
                resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            } catch (e: Exception) {
                Log.w(TAG, "Could not insert $displayName (attempt ${attempt + 1})", e)
                null
            }
            attempt++
        }
        val pending = uri ?: return SaveResult(null)

        val written = try {
            resolver.openOutputStream(pending)?.use { raw ->
                BufferedOutputStream(raw, BUFFER_SIZE).use { output ->
                    copyStream(input, output, needHash, expectedSize)
                }
            } ?: CopyOutcome(false, 0L, null)
        } catch (e: IOException) {
            Log.e(TAG, "Could not write $name", e)
            CopyOutcome(false, 0L, null)
        } catch (e: SecurityException) {
            Log.e(TAG, "Could not write $name", e)
            CopyOutcome(false, 0L, null)
        }
        if (!written.ok || written.bytes <= 0L ||
            (expectedSize > 0L && written.bytes != expectedSize)
        ) {
            runCatching { resolver.delete(pending, null, null) }
            return SaveResult(null)
        }

        val sha = written.sha
        if (needHash && sha != null) {
            val duplicate = if (knownSize || expectedSize <= 0L) {
                findDuplicate(context, written.bytes, sha)
            } else {
                null
            }
            if (duplicate != null) {
                runCatching { resolver.delete(pending, null, null) }
                return SaveResult(null, duplicateOf = duplicate, sizeBytes = written.bytes)
            }
        }

        // Commit only after the full stream is verified on disk. A failed commit
        // removes the pending row so no partial file stays behind.
        val committed = try {
            resolver.update(
                pending,
                ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                null,
                null
            ) > 0
        } catch (e: Exception) {
            Log.e(TAG, "Could not commit $name", e)
            false
        }
        if (!committed) {
            runCatching { resolver.delete(pending, null, null) }
            return SaveResult(null)
        }
        val persisted = persistedSize(context, pending, written.bytes)
        if (persisted <= 0L || (expectedSize > 0L && persisted != expectedSize)) {
            runCatching { resolver.delete(pending, null, null) }
            return SaveResult(null)
        }
        if (sha != null) remember(context, displayNameFor(context, pending, name), persisted, sha)
        return SaveResult(pending, sizeBytes = persisted)
    }

    /**
     * Writes into the folder the user picked with the system folder picker. The tree URI
     * carries a persisted grant, so this works after a restart without any permission.
     */
    private fun saveToTree(
        context: Context,
        treeUri: Uri,
        name: String,
        input: InputStream,
        needHash: Boolean,
        knownSize: Boolean,
        expectedSize: Long
    ): SaveResult {
        val resolver = context.contentResolver
        val parent = DocumentsContract.buildDocumentUriUsingTree(
            treeUri,
            DocumentsContract.getTreeDocumentId(treeUri)
        )
        var docUri: Uri? = null
        var attempt = 0
        while (docUri == null && attempt <= MAX_NAME_RETRIES) {
            val displayName = if (attempt == 0) name else indexedName(name, attempt)
            docUri = try {
                DocumentsContract.createDocument(
                    resolver,
                    parent,
                    mimeFor(displayName),
                    displayName
                )
            } catch (e: Exception) {
                Log.w(TAG, "Could not create $displayName (attempt ${attempt + 1})", e)
                null
            }
            attempt++
        }
        val target = docUri ?: return SaveResult(null)

        val written = try {
            resolver.openOutputStream(target)?.use { raw ->
                BufferedOutputStream(raw, BUFFER_SIZE).use { output ->
                    copyStream(input, output, needHash, expectedSize)
                }
            } ?: CopyOutcome(false, 0L, null)
        } catch (e: Exception) {
            Log.e(TAG, "Could not write $name", e)
            CopyOutcome(false, 0L, null)
        }
        if (!written.ok || written.bytes <= 0L ||
            (expectedSize > 0L && written.bytes != expectedSize)
        ) {
            runCatching { DocumentsContract.deleteDocument(resolver, target) }
            return SaveResult(null)
        }

        val sha = written.sha
        if (needHash && sha != null) {
            val duplicate = if (knownSize || expectedSize <= 0L) {
                findDuplicate(context, written.bytes, sha)
            } else {
                null
            }
            if (duplicate != null) {
                runCatching { DocumentsContract.deleteDocument(resolver, target) }
                return SaveResult(null, duplicateOf = duplicate, sizeBytes = written.bytes)
            }
        }
        val persisted = persistedSize(context, target, written.bytes)
        if (persisted <= 0L || (expectedSize > 0L && persisted != expectedSize)) {
            runCatching { DocumentsContract.deleteDocument(resolver, target) }
            return SaveResult(null)
        }
        if (sha != null) remember(context, name, persisted, sha)
        return SaveResult(target, sizeBytes = persisted)
    }

    private fun saveToAppFolder(
        context: Context,
        name: String,
        input: InputStream,
        needHash: Boolean,
        knownSize: Boolean,
        expectedSize: Long,
        subfolder: String?
    ): SaveResult {
        val baseDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: context.filesDir
        val dir = if (subfolder.isNullOrBlank()) baseDir else File(baseDir, subfolder)
        dir.mkdirs()

        // Name collisions are decided before writing, so an identical repeat does not
        // need a temporary file at all unless hashing says it is a real duplicate.
        val target = uniqueFile(dir, name)
        val staging = File(dir, ".incoming-${System.nanoTime()}")
        val outcome = try {
            BufferedOutputStream(staging.outputStream(), BUFFER_SIZE).use { output ->
                copyStream(input, output, needHash, expectedSize)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Could not write $name", e)
            staging.delete()
            return SaveResult(null)
        }
        if (!outcome.ok || outcome.bytes <= 0L ||
            (expectedSize > 0L && outcome.bytes != expectedSize)
        ) {
            staging.delete()
            return SaveResult(null)
        }

        val sha = outcome.sha
        if (needHash && sha != null) {
            val duplicate = if (knownSize || expectedSize <= 0L) {
                findDuplicate(context, outcome.bytes, sha)
            } else {
                null
            }
            if (duplicate != null) {
                staging.delete()
                return SaveResult(null, duplicateOf = duplicate, sizeBytes = outcome.bytes)
            }
        }
        if (!staging.renameTo(target)) {
            try {
                staging.copyTo(target, overwrite = true)
            } catch (e: Exception) {
                Log.e(TAG, "Could not finish $name", e)
                staging.delete()
                target.delete()
                return SaveResult(null)
            }
            staging.delete()
        }
        val persisted = target.length()
        if (persisted <= 0L || persisted != outcome.bytes ||
            (expectedSize > 0L && persisted != expectedSize)
        ) {
            target.delete()
            staging.delete()
            return SaveResult(null)
        }
        if (sha != null) remember(context, target.name, persisted, sha)
        return SaveResult(Uri.fromFile(target), sizeBytes = persisted)
    }

    internal class CopyOutcome(val ok: Boolean, val bytes: Long, val sha: String?)

    /**
     * Copies [input] to [output] with a 1 MB buffer. The SHA-256 pass is optional, so a
     * save with the duplicate check off writes the bytes and nothing else.
     */
    internal fun copyStream(
        input: InputStream,
        output: OutputStream,
        hash: Boolean,
        expectedSize: Long = 0L
    ): CopyOutcome {
        val digest = if (hash) MessageDigest.getInstance("SHA-256") else null
        val buffer = ByteArray(BUFFER_SIZE)
        var total = 0L
        input.use { stream ->
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                if (read == 0) continue
                digest?.update(buffer, 0, read)
                output.write(buffer, 0, read)
                total += read
            }
        }
        output.flush()
        // An empty or short stream must not become a saved RECEIVED file. The caller
        // deletes the partial target when ok is false.
        if (total <= 0L) return CopyOutcome(false, total, null)
        if (expectedSize > 0L && total != expectedSize) {
            return CopyOutcome(false, total, null)
        }
        val sha = digest?.digest()?.joinToString("") { "%02x".format(it) }
        return CopyOutcome(true, total, sha)
    }

    /** Display name MediaStore actually used, for the index entry. */
    private fun displayNameFor(context: Context, uri: Uri, fallback: String): String {
        return try {
            context.contentResolver.query(
                uri,
                arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            } ?: fallback
        } catch (e: Exception) {
            fallback
        }
    }

    /** Reads back the committed size; falls back to the written count if unknown. */
    private fun persistedSize(context: Context, uri: Uri, fallback: Long): Long {
        return try {
            context.contentResolver.query(
                uri,
                arrayOf(android.provider.OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(android.provider.OpenableColumns.SIZE)
                    if (index >= 0 && !cursor.isNull(index)) {
                        val size = cursor.getLong(index)
                        if (size >= 0L) return size
                    }
                }
            }
            fallback
        } catch (e: Exception) {
            fallback
        }
    }

    // ------------------------------------------------------------------- index

    private fun findDuplicate(context: Context, size: Long, sha: String): String? {
        if (size <= 0L) return null
        return readIndex(context)
            .firstOrNull { it.size == size && it.sha == sha }
            ?.name
    }

    private fun remember(context: Context, name: String, size: Long, sha: String) {
        // Incognito leaves no received-file index behind either.
        if (AppPreferences.isIncognito(context)) return
        val entries = readIndex(context)
            .filterNot { it.size == size && it.sha == sha }
            .toMutableList()
        entries.add(0, IndexEntry(name, size, sha))
        writeIndex(context, entries.take(INDEX_LIMIT))
    }

    /** Removes the received-file duplicate index and its temp file. */
    fun clearIndex(context: Context) {
        val app = context.applicationContext
        runCatching {
            File(app.filesDir, INDEX_FILE).delete()
            File(app.filesDir, "$INDEX_FILE.tmp").delete()
        }
    }

    private fun readIndex(context: Context): List<IndexEntry> {
        return try {
            val file = File(context.filesDir, INDEX_FILE)
            if (!file.exists()) return emptyList()
            val array = JSONArray(file.readText())
            (0 until array.length()).mapNotNull { index ->
                val obj = array.optJSONObject(index) ?: return@mapNotNull null
                val sha = obj.optString("sha").takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                IndexEntry(
                    name = obj.optString("name", "received-file"),
                    size = obj.optLong("size", 0L),
                    sha = sha
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not read the received-file index", e)
            emptyList()
        }
    }

    private fun writeIndex(context: Context, entries: List<IndexEntry>) {
        try {
            val array = JSONArray()
            entries.forEach { entry ->
                array.put(
                    JSONObject()
                        .put("name", entry.name)
                        .put("size", entry.size)
                        .put("sha", entry.sha)
                )
            }
            val target = File(context.filesDir, INDEX_FILE)
            val temp = File(context.filesDir, "$INDEX_FILE.tmp")
            temp.writeText(array.toString())
            if (!temp.renameTo(target)) {
                target.writeText(array.toString())
                temp.delete()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not write the received-file index", e)
        }
    }

    // ------------------------------------------------------------------ naming

    private fun sanitize(raw: String): String {
        val cleaned = raw.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[\\r\\n\\t\"\\\\:*?<>|]"), "_")
            .trim()
        val safe = cleaned.ifBlank { "received-file" }
        if (safe.length <= MAX_NAME_LENGTH) return safe
        val dot = safe.lastIndexOf('.')
        val extension = if (dot in 1 until safe.length - 1) safe.substring(dot) else ""
        return safe.substring(0, (MAX_NAME_LENGTH - extension.length).coerceAtLeast(1)) + extension
    }

    private fun indexedName(name: String, index: Int): String {
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val extension = if (dot > 0) name.substring(dot) else ""
        return "$base ($index)$extension"
    }

    /**
     * First free display name in [relativePath] for MediaStore.Downloads, so a second
     * copy of "report.pdf" lands as "report (1).pdf" instead of overwriting or failing.
     * If the provider refuses the query, [name] is returned and the insert retry handles it.
     */
    private fun uniqueMediaStoreName(
        resolver: android.content.ContentResolver,
        relativePath: String,
        name: String
    ): String {
        val taken = HashSet<String>()
        try {
            // MediaStore stores RELATIVE_PATH with a trailing slash for some providers.
            val candidates = arrayOf(relativePath, "$relativePath/")
            for (path in candidates) {
                val cursor = resolver.query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
                    "${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
                    arrayOf(path),
                    null
                ) ?: continue
                cursor.use {
                    while (it.moveToNext()) {
                        val existing = it.getString(0)
                        if (!existing.isNullOrBlank()) taken.add(existing)
                    }
                }
                if (taken.isNotEmpty()) break
            }
        } catch (e: Exception) {
            return name
        }
        if (name !in taken) return name
        var index = 1
        while (indexedName(name, index) in taken) index++
        return indexedName(name, index)
    }

    private fun uniqueFile(dir: File, name: String): File {
        var candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val extension = if (dot > 0) name.substring(dot) else ""
        var index = 1
        while (candidate.exists()) {
            candidate = File(dir, "$base ($index)$extension")
            index++
        }
        return candidate
    }
}
