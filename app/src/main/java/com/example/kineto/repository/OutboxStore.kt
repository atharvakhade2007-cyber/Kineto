package com.example.kineto.repository

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import java.io.File
import java.util.UUID

/**
 * Keeps private copies of shared files whose provider only granted temporary access.
 *
 * A normal ACTION_SEND intent grants read access to the receiving activity, but that
 * grant is revoked when the task goes away. A queue entry pointing at the original
 * content URI would therefore disappear after a restart. Copying those files into
 * the app's no-backup directory keeps them downloadable until the user clears them.
 */
object OutboxStore {

    private const val TAG = "OutboxStore"
    private const val DIRECTORY = "outbox"
    private const val BUFFER_SIZE = 256 * 1024
    private const val MAX_NAME_LENGTH = 120

    /**
     * Returns true when [uri] stays readable after a process restart. For content
     * URIs this takes the persistable read grant when the sender offered one.
     */
    fun retainAccess(context: Context, uri: Uri): Boolean {
        if (uri.scheme == "file") {
            return uri.path?.let { File(it).canRead() } == true
        }
        if (uri.scheme != "content") return false
        return try {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
            true
        } catch (e: SecurityException) {
            Log.d(TAG, "Provider only granted temporary access for $uri")
            false
        } catch (e: Exception) {
            Log.d(TAG, "Could not persist access for $uri", e)
            false
        }
    }

    /** Copies [uri] into the private outbox and returns the new file URI. */
    fun copy(context: Context, uri: Uri, displayName: String): Uri? {
        val dir = File(context.noBackupFilesDir, DIRECTORY)
        if (!dir.exists() && !dir.mkdirs()) {
            Log.w(TAG, "Could not create the outbox directory")
            return null
        }

        val name = sanitize(displayName)
        val target = File(dir, "${UUID.randomUUID()}-$name")
        val temp = File(dir, "${target.name}.part")
        return try {
            val opened = context.contentResolver.openInputStream(uri)
            if (opened == null) {
                Log.w(TAG, "Could not open $uri for copying")
                return null
            }
            opened.use { input ->
                temp.outputStream().use { output ->
                    input.copyTo(output, BUFFER_SIZE)
                }
            }
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
            Uri.fromFile(target)
        } catch (e: Exception) {
            Log.w(TAG, "Could not copy $uri into the outbox", e)
            temp.delete()
            target.delete()
            null
        }
    }

    /** Deletes a file created by [copy]; every other URI is ignored. */
    fun delete(context: Context, uri: Uri) {
        if (uri.scheme != "file") return
        val path = uri.path ?: return
        try {
            val outbox = File(context.noBackupFilesDir, DIRECTORY).canonicalFile
            val target = File(path).canonicalFile
            if (target.parentFile == outbox) {
                target.delete()
            }
        } catch (e: Exception) {
            Log.d(TAG, "Could not delete $uri", e)
        }
    }

    /** Removes files left behind by a crash or an interrupted copy. */
    fun prune(context: Context, referencedPaths: Set<String>) {
        val dir = File(context.noBackupFilesDir, DIRECTORY)
        val files = dir.listFiles() ?: return
        for (file in files) {
            if (file.absolutePath !in referencedPaths) {
                file.delete()
            }
        }
    }

    private fun sanitize(raw: String): String {
        val cleaned = raw.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[\\r\\n\\t\"\\\\:*?<>|]"), "_")
            .trim()
        val safe = cleaned.ifBlank { "file" }
        if (safe.length <= MAX_NAME_LENGTH) return safe
        val dot = safe.lastIndexOf('.')
        val ext = if (dot in 1 until safe.length - 1) safe.substring(dot) else ""
        return safe.substring(0, (MAX_NAME_LENGTH - ext.length).coerceAtLeast(1)) + ext
    }
}
