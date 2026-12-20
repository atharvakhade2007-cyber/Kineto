package com.example.kineto.repository

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import java.io.File
import java.io.InputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Packs a folder the user picked into one .zip file, so it can travel as a single item.
 *
 * The folder is walked with [DocumentsContract], so no extra library is needed. The zip is
 * written straight into the app's private outbox: the phone needs free space for one copy
 * of the folder, nothing more.
 */
object FolderZip {

    private const val TAG = "FolderZip"

    /** A cap so a wrong pick cannot run for ever. */
    private const val MAX_FILES = 4000
    private const val MAX_DEPTH = 16
    private const val BUFFER = 256 * 1024

    /** Zip-slip and zip-bomb guards. */
    const val MAX_UNPACKED_BYTES = 4L * 1024 * 1024 * 1024
    const val MAX_ENTRY_BYTES = 1024L * 1024 * 1024

    /**
     * True when a zip entry name is safe to extract: relative only, no drive prefix,
     * no backslash, no "." or ".." segment, no null byte.
     */
    fun isSafeEntryName(raw: String): Boolean {
        val name = raw.trim()
        if (name.isEmpty() || name.length > 512) return false
        if (name.contains('\u0000') || name.startsWith("/") || name.startsWith("\\")) return false
        if (Regex("^[A-Za-z]:").containsMatchIn(name)) return false
        if (name.contains('\\')) return false
        return name.split('/').none { it == ".." || it == "." || it.isEmpty() }
    }

    /**
     * Extracts [zipStream] into [destDir] with streaming writes only: no whole archive is
     * buffered in RAM. Rejects unsafe entry names, too many entries and oversized output.
     */
    fun extractSafely(zipStream: InputStream, destDir: File): Boolean {
        val root = destDir.toPath().toAbsolutePath().normalize()
        if (!destDir.exists() && !destDir.mkdirs()) return false
        var entries = 0
        var total = 0L
        val buffer = ByteArray(BUFFER)
        try {
            ZipInputStream(zipStream).use { zip ->
                while (true) {
                    val entry: ZipEntry = zip.nextEntry ?: break
                    entries++
                    if (entries > MAX_FILES) return false
                    if (!isSafeEntryName(entry.name)) return false
                    val target = File(destDir, entry.name)
                    val normalized = target.toPath().toAbsolutePath().normalize()
                    if (normalized != root && !normalized.startsWith(root)) return false
                    if (entry.isDirectory) {
                        if (!target.exists() && !target.mkdirs()) return false
                        zip.closeEntry()
                        continue
                    }
                    target.parentFile?.let { if (!it.exists()) it.mkdirs() }
                    var written = 0L
                    target.outputStream().use { output ->
                        while (true) {
                            val read = zip.read(buffer)
                            if (read < 0) break
                            written += read
                            total += read
                            if (written > MAX_ENTRY_BYTES || total > MAX_UNPACKED_BYTES) {
                                return false
                            }
                            output.write(buffer, 0, read)
                        }
                    }
                    zip.closeEntry()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unsafe or broken archive rejected", e)
            return false
        }
        return true
    }

    class Result(val uri: Uri, val name: String, val size: Long)

    fun zip(context: Context, tree: Uri): Result? {
        val resolver = context.contentResolver
        val rootId = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull()
            ?: return null
        val rootUri = DocumentsContract.buildDocumentUriUsingTree(tree, rootId)
        val rootName = queryName(context, rootUri) ?: "Folder"
        val dir = File(context.noBackupFilesDir, "outbox")
        if (!dir.exists() && !dir.mkdirs()) return null

        val displayName = sanitize(rootName).removeSuffix(".zip") + ".zip"
        val target = File(dir, "${UUID.randomUUID()}-$displayName")
        var count = 0
        try {
            ZipOutputStream(target.outputStream().buffered(BUFFER)).use { zip ->
                val stack = ArrayDeque<Pair<String, String>>()
                stack.addLast(rootId to "")
                var depthGuard = 0
                while (stack.isNotEmpty() && count < MAX_FILES && depthGuard < 200_000) {
                    depthGuard++
                    val (docId, path) = stack.removeLast()
                    val children = childrenOf(context, tree, docId)
                    for (child in children) {
                        if (count >= MAX_FILES) break
                        val childPath = if (path.isEmpty()) child.name else "$path/${child.name}"
                        if (child.directory) {
                            if (childPath.count { it == '/' } < MAX_DEPTH) {
                                stack.addLast(child.id to childPath)
                            }
                        } else {
                            val fileUri = DocumentsContract.buildDocumentUriUsingTree(tree, child.id)
                            val input = runCatching { resolver.openInputStream(fileUri) }.getOrNull()
                                ?: continue
                            input.use { stream ->
                                zip.putNextEntry(ZipEntry(childPath))
                                stream.copyTo(zip, BUFFER)
                                zip.closeEntry()
                            }
                            count++
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not zip $tree", e)
            target.delete()
            return null
        }
        if (count == 0) {
            target.delete()
            return null
        }
        return Result(Uri.fromFile(target), displayName, target.length())
    }

    private class Child(val id: String, val name: String, val directory: Boolean)

    private fun childrenOf(context: Context, tree: Uri, parentId: String): List<Child> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        val list = ArrayList<Child>()
        runCatching {
            context.contentResolver.query(
                childrenUri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE
                ),
                null,
                null,
                null
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getString(0) ?: continue
                    val name = cursor.getString(1)?.takeIf { it.isNotBlank() } ?: continue
                    val mime = cursor.getString(2).orEmpty()
                    list += Child(id, sanitize(name), mime == DocumentsContract.Document.MIME_TYPE_DIR)
                }
            }
        }.onFailure { Log.w(TAG, "Could not list $parentId", it) }
        return list
    }

    private fun queryName(context: Context, document: Uri): String? = runCatching {
        context.contentResolver.query(
            document,
            arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()

    private fun sanitize(raw: String): String {
        val cleaned = raw.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[\\r\\n\\t\"\\\\:*?<>|]"), "_")
            .trim()
        return cleaned.ifBlank { "file" }.take(120)
    }
}
