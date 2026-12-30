package com.example.kineto.repository

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.kineto.model.QueuedItem
import com.example.kineto.prefs.AppPreferences
import com.example.kineto.widget.KinetoWidgetProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * On-device history of finished transfers in both directions. Entries stay for 48 hours
 * and older records are pruned on load and on every write. Incognito records nothing.
 *
 * File availability is checked live from the stored URI, so a deleted file is reported
 * as missing without changing the saved history record.
 */
object HistoryStore {

    private const val TAG = "HistoryStore"
    private const val FILE_NAME = "history_48h.json"
    private const val RETENTION_MS = 48L * 60L * 60L * 1000L
    private const val MAX_ENTRIES = 500

    const val DIR_SENT = "SENT"
    const val DIR_RECEIVED = "RECEIVED"

    data class Entry(
        val id: String,
        val name: String,
        val mimeType: String,
        val sizeBytes: Long,
        val direction: String,
        val transport: String,
        val at: Long,
        val status: String,
        val uri: String = "",
        val path: String = ""
    )

    private val _entries = MutableStateFlow<List<Entry>>(emptyList())
    val entries: StateFlow<List<Entry>> = _entries.asStateFlow()

    @Volatile
    private var appContext: Context? = null

    @Synchronized
    fun init(context: Context) {
        if (appContext != null) return
        val ctx = context.applicationContext
        appContext = ctx
        _entries.value = read(ctx)
    }

    /** Adds one finished transfer to the 2-day history. */
    fun record(
        context: Context,
        item: QueuedItem,
        status: String,
        direction: String,
        transport: String
    ) {
        if (item.previewSessionId != null) return
        val uri = item.contentUri.toString()
        if (isPreviewCacheUri(context, uri)) return
        add(
            context,
            Entry(
                id = item.id,
                name = item.fileName,
                mimeType = item.mimeType,
                sizeBytes = item.sizeBytes,
                direction = direction,
                transport = transport,
                at = System.currentTimeMillis(),
                status = status,
                uri = uri,
                path = item.contentUri.path ?: item.fileName
            )
        )
    }

    @Synchronized
    fun add(context: Context, entry: Entry) {
        val ctx = context.applicationContext
        if (AppPreferences.isIncognito(ctx)) return
        // Preview-only stream cache files are never downloadable history entries.
        if (isPreviewCacheUri(ctx, entry.uri)) return
        init(ctx)
        val now = System.currentTimeMillis()
        val next = (listOf(entry) + _entries.value.filterNot { it.id == entry.id })
            .filter { now - it.at < RETENTION_MS }
            .take(MAX_ENTRIES)
        _entries.value = next
        persist(ctx, next)
        KinetoWidgetProvider.requestUpdate(ctx)
    }

    @Synchronized
    fun remove(context: Context, id: String) {
        val ctx = context.applicationContext
        val next = _entries.value.filterNot { it.id == id }
        if (next.size == _entries.value.size) return
        _entries.value = next
        persist(ctx, next)
        KinetoWidgetProvider.requestUpdate(ctx)
    }

    fun find(id: String): Entry? = _entries.value.firstOrNull { it.id == id }

    @Synchronized
    fun clear(context: Context) {
        val ctx = context.applicationContext
        _entries.value = emptyList()
        runCatching {
            File(ctx.filesDir, FILE_NAME).delete()
            File(ctx.filesDir, "$FILE_NAME.tmp").delete()
        }
        KinetoWidgetProvider.requestUpdate(ctx, immediate = true)
    }

    /** True for a file URI that points inside the app cache (preview-only stream data). */
    fun isPreviewCacheUri(context: Context, rawUri: String): Boolean {
        if (rawUri.isBlank()) return false
        val uri = runCatching { Uri.parse(rawUri) }.getOrNull() ?: return false
        if (uri.scheme != "file") return false
        val path = uri.path ?: return false
        val cacheRoot = runCatching { context.applicationContext.cacheDir.canonicalPath }
            .getOrNull() ?: return false
        return path.startsWith(cacheRoot + File.separator) || path == cacheRoot
    }

    /** True when the file recorded in [entry] still exists and can be opened. */
    fun isAvailable(context: Context, entry: Entry): Boolean {
        val raw = entry.uri.takeIf { it.isNotBlank() } ?: return false
        if (isPreviewCacheUri(context, raw)) return false
        val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return false
        return try {
            if (uri.scheme == "file") {
                val file = uri.path?.let { File(it) } ?: return false
                file.exists() && file.isFile && file.canRead()
            } else {
                context.contentResolver.openInputStream(uri)?.use { true } ?: false
            }
        } catch (e: IOException) {
            false
        } catch (e: SecurityException) {
            false
        }
    }

    /** Streaming SHA-256 of the recorded file, or an empty string when missing. */
    fun sha256(context: Context, entry: Entry): String {
        if (!isAvailable(context, entry)) return ""
        return try {
            val uri = Uri.parse(entry.uri)
            val input = if (uri.scheme == "file") {
                uri.path?.let { File(it).inputStream() }
            } else {
                context.contentResolver.openInputStream(uri)
            } ?: return ""
            input.use { stream ->
                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(256 * 1024)
                while (true) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
                digest.digest().joinToString("") { "%02x".format(it) }
            }
        } catch (e: IOException) {
            Log.w(TAG, "Could not hash ${entry.name}", e)
            ""
        } catch (e: SecurityException) {
            Log.w(TAG, "Could not hash ${entry.name}", e)
            ""
        }
    }

    private fun read(context: Context): List<Entry> {
        return try {
            val file = File(context.filesDir, FILE_NAME)
            if (!file.exists()) return emptyList()
            val now = System.currentTimeMillis()
            val array = JSONArray(file.readText())
            val kept = (0 until array.length()).mapNotNull { index ->
                val obj = array.optJSONObject(index) ?: return@mapNotNull null
                val at = obj.optLong("at", 0L)
                if (now - at >= RETENTION_MS) return@mapNotNull null
                val uri = obj.optString("uri", "")
                if (isPreviewCacheUri(context, uri)) return@mapNotNull null
                val status = obj.optString("status", QueuedItem.STATUS_COMPLETED)
                val direction = obj.optString("direction").takeIf {
                    it == DIR_SENT || it == DIR_RECEIVED
                } ?: if (status == QueuedItem.STATUS_RECEIVED) DIR_RECEIVED else DIR_SENT
                Entry(
                    id = obj.optString("id"),
                    name = obj.optString("name", "file"),
                    mimeType = obj.optString("mimeType", "application/octet-stream"),
                    sizeBytes = obj.optLong("sizeBytes", 0L),
                    direction = direction,
                    transport = obj.optString("transport", "Browser").let { value ->
                        if (value.endsWith("browser", ignoreCase = true)) "Browser" else value
                    },
                    at = at,
                    status = status,
                    uri = uri,
                    path = obj.optString("path", "")
                )
            }
            if (kept.size != array.length()) persist(context, kept)
            kept
        } catch (e: IOException) {
            Log.w(TAG, "Could not read history", e)
            emptyList()
        } catch (e: JSONException) {
            Log.w(TAG, "Could not read history", e)
            emptyList()
        }
    }

    private fun persist(context: Context, entries: List<Entry>) {
        try {
            val array = JSONArray()
            entries.forEach { entry ->
                array.put(
                    JSONObject()
                        .put("id", entry.id)
                        .put("name", entry.name)
                        .put("mimeType", entry.mimeType)
                        .put("sizeBytes", entry.sizeBytes)
                        .put("direction", entry.direction)
                        .put("transport", entry.transport)
                        .put("at", entry.at)
                        .put("status", entry.status)
                        .put("uri", entry.uri)
                        .put("path", entry.path)
                )
            }
            val target = File(context.filesDir, FILE_NAME)
            val temp = File(context.filesDir, "$FILE_NAME.tmp")
            temp.writeText(array.toString())
            if (!temp.renameTo(target)) {
                target.writeText(array.toString())
                temp.delete()
            }
        } catch (e: IOException) {
            Log.w(TAG, "Could not save history", e)
        } catch (e: JSONException) {
            Log.w(TAG, "Could not save history", e)
        }
    }
}
