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
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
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
        return try {
            when {
                treeUri != null -> saveToTree(context, treeUri, name, input, needHash, knownSize, expectedSize)
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                    saveToMediaStore(context, name, input, needHash, knownSize, expectedSize)
                else -> saveToAppFolder(context, name, input, needHash, knownSize, expectedSize)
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
        expectedSize: Long
    ): SaveResult {
        val resolver = context.contentResolver
        // A file with this name may already be in Downloads/Kineto, and MediaStore
        // then refuses the insert (duplicate path). Retry under a numbered name.
        var uri: Uri? = null
        var attempt = 0
        while (uri == null && attempt <= MAX_NAME_RETRIES) {
            val displayName = if (attempt == 0) name else indexedName(name, attempt)
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeFor(displayName))
                put(
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS + "/Kineto"
                )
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
                    copyStream(input, output, needHash)
                }
            } ?: CopyOutcome(false, 0L, null)
        } catch (e: Exception) {
            Log.e(TAG, "Could not write $name", e)
            CopyOutcome(false, 0L, null)
        }
        if (!written.ok) {
            resolver.delete(pending, null, null)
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
                resolver.delete(pending, null, null)
                Log.d(TAG, "Skipped identical copy of $duplicate")
                return SaveResult(null, duplicateOf = duplicate, sizeBytes = written.bytes)
            }
        }

        resolver.update(
            pending,
            ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
            null,
            null
        )
        if (sha != null) remember(context, displayNameFor(context, pending, name), written.bytes, sha)
        return SaveResult(pending, sizeBytes = written.bytes)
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
                    copyStream(input, output, needHash)
                }
            } ?: CopyOutcome(false, 0L, null)
        } catch (e: Exception) {
            Log.e(TAG, "Could not write $name", e)
            CopyOutcome(false, 0L, null)
        }
        if (!written.ok) {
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
        if (sha != null) remember(context, name, written.bytes, sha)
        return SaveResult(target, sizeBytes = written.bytes)
    }

    private fun saveToAppFolder(
        context: Context,
        name: String,
        input: InputStream,
        needHash: Boolean,
        knownSize: Boolean,
        expectedSize: Long
    ): SaveResult {
        val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: context.filesDir
        dir.mkdirs()

        // Name collisions are decided before writing, so an identical repeat does not
        // need a temporary file at all unless hashing says it is a real duplicate.
        val target = uniqueFile(dir, name)
        val staging = File(dir, ".incoming-${System.nanoTime()}")
        val outcome = try {
            BufferedOutputStream(staging.outputStream(), BUFFER_SIZE).use { output ->
                copyStream(input, output, needHash)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Could not write $name", e)
            staging.delete()
            return SaveResult(null)
        }
        if (!outcome.ok) {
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
                return SaveResult(null)
            }
            staging.delete()
        }
        if (sha != null) remember(context, target.name, outcome.bytes, sha)
        return SaveResult(Uri.fromFile(target), sizeBytes = outcome.bytes)
    }

    private class CopyOutcome(val ok: Boolean, val bytes: Long, val sha: String?)

    /**
     * Copies [input] to [output] with a 1 MB buffer. The SHA-256 pass is optional, so a
     * save with the duplicate check off writes the bytes and nothing else.
     */
    private fun copyStream(
        input: InputStream,
        output: OutputStream,
        hash: Boolean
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

    // ------------------------------------------------------------------- index

    private fun findDuplicate(context: Context, size: Long, sha: String): String? {
        if (size <= 0L) return null
        return readIndex(context)
            .firstOrNull { it.size == size && it.sha == sha }
            ?.name
    }

    private fun remember(context: Context, name: String, size: Long, sha: String) {
        val entries = readIndex(context)
            .filterNot { it.size == size && it.sha == sha }
            .toMutableList()
        entries.add(0, IndexEntry(name, size, sha))
        writeIndex(context, entries.take(INDEX_LIMIT))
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
