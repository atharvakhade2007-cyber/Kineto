package com.example.kineto.repository

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import com.example.kineto.model.QueuedItem
import com.example.kineto.prefs.AppPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ThreadLocalRandom

/**
 * Singleton repository that owns the single source of truth for the shared file queue,
 * the shared session PIN and the server running flag.
 *
 * The Ktor service, the ViewModel and the Compose UI all run in the same process and
 * observe the same StateFlows, so they always see identical state.
 *
 * The queue is persisted to a small JSON file so it survives the activity or process
 * being killed, and shared content URIs are granted persistable read permission.
 */
object TransferQueueRepository {

    private const val TAG = "TransferQueueRepository"
    private const val QUEUE_FILE = "queue.json"

    private val _queue = MutableStateFlow<List<QueuedItem>>(emptyList())
    val queue: StateFlow<List<QueuedItem>> = _queue.asStateFlow()

    private val _sessionPin = MutableStateFlow(generatePin())
    val sessionPin: StateFlow<String> = _sessionPin.asStateFlow()

    private val _serverRunning = MutableStateFlow(false)
    val serverRunning: StateFlow<Boolean> = _serverRunning.asStateFlow()

    /** Bumped on every visible change so the PC web UI can poll cheaply with an ETag. */
    @Volatile
    var revision: Long = 0L
        private set

    @Volatile
    private var appContext: Context? = null

    /**
     * Queue entries added while Incognito mode was on. They still work for the current
     * session, but are never written to queue.json, so a restart leaves no trace.
     */
    private val incognitoIds = java.util.Collections.synchronizedSet(HashSet<String>())

    /**
     * All disk work (permissions, queue JSON, readability checks) runs here so the main
     * thread never touches the filesystem or a ContentProvider.
     */
    private val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "kineto-queue-io").apply { isDaemon = true }
    }

    /** Loads the persisted queue. Safe to call more than once. */
    fun init(context: Context) {
        if (appContext != null) return
        val ctx = context.applicationContext
        appContext = ctx
        val restored = readPersisted(ctx)
        // Copies made for temporary share grants are kept until the queue entry is
        // removed. Anything else in the folder is a leftover from a crash.
        val referencedPaths = restored
            .mapNotNull { it.contentUri.takeIf { uri -> uri.scheme == "file" }?.path }
            .toSet()
        ioExecutor.execute { OutboxStore.prune(ctx, referencedPaths) }
        if (restored.isEmpty()) return
        _queue.value = restored
        revision++
        // Providers can die between sessions, so drop entries the phone can no longer
        // read instead of showing downloads that are guaranteed to fail.
        ioExecutor.execute { validateRestored(ctx, restored) }
    }

    /**
     * Adds an item to the queue and persists it.
     *
     * Returns false when the item is already queued, so the caller can delete a
     * freshly made outbox copy that will not be used.
     */
    @Synchronized
    fun enqueue(item: QueuedItem): Boolean {
        val duplicate = _queue.value.any {
            it.contentUri == item.contentUri &&
                (it.status == QueuedItem.STATUS_QUEUED || it.status == QueuedItem.STATUS_DOWNLOADING)
        }
        if (duplicate) return false

        val incognito = appContext?.let { AppPreferences.isIncognito(it) } ?: false
        if (incognito) {
            incognitoIds.add(item.id)
        } else {
            ioExecutor.execute { persistPermission(item.contentUri) }
        }
        _queue.value = _queue.value + item
        bump()
        return true
    }

    /** Removes a single item by ID (e.g. after it has been sent). */
    @Synchronized
    fun remove(id: String) {
        val removed = _queue.value.firstOrNull { it.id == id } ?: return
        _queue.value = _queue.value.filterNot { it.id == id }
        incognitoIds.remove(id)
        bump()
        releaseResourcesIfUnused(removed.contentUri)
    }

    /** Clears the entire queue. */
    @Synchronized
    fun clear() {
        if (_queue.value.isEmpty()) return
        val removed = _queue.value
        _queue.value = emptyList()
        incognitoIds.clear()
        bump()
        removed.map { it.contentUri }.distinct().forEach { uri ->
            releaseResourcesIfUnused(uri)
        }
    }

    /** Updates one item's transfer status. */
    @Synchronized
    fun markStatus(id: String, status: String) {
        var changed = false
        val updated = _queue.value.map { item ->
            if (item.id == id && item.status != status) {
                changed = true
                item.copy(status = status)
            } else {
                item
            }
        }
        if (!changed) return
        _queue.value = updated
        bump()
    }

    /** Replaces the session PIN with a fresh random one and returns it. */
    @Synchronized
    fun regeneratePin(): String {
        val pin = generatePin()
        _sessionPin.value = pin
        return pin
    }

    fun setServerRunning(running: Boolean) {
        if (_serverRunning.value == running) return
        _serverRunning.value = running
        revision++
    }

    private fun bump() {
        revision++
        val snapshot = _queue.value
        ioExecutor.execute { persist(snapshot) }
    }

    /**
     * Keeps the URI readable after this process restarts. Not every provider allows
     * persistable grants, so a refusal is handled quietly.
     */
    private fun persistPermission(uri: Uri) {
        val ctx = appContext ?: return
        if (uri.scheme != "content") return
        try {
            ctx.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (e: SecurityException) {
            Log.d(TAG, "Provider does not allow persistable access for $uri")
        } catch (e: Exception) {
            Log.d(TAG, "Could not persist access for $uri", e)
        }
    }

    private fun releaseResourcesIfUnused(uri: Uri) {
        ioExecutor.execute {
            // Check the live queue now, not when the removal was requested: the same
            // URI may have been added back while this task waited in line.
            if (_queue.value.any { it.contentUri == uri }) return@execute
            val ctx = appContext ?: return@execute
            if (uri.scheme == "content") {
                try {
                    ctx.contentResolver.releasePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (e: SecurityException) {
                    // The provider never granted a persistable permission.
                } catch (e: Exception) {
                    Log.d(TAG, "Could not release access for $uri", e)
                }
            }
            OutboxStore.delete(ctx, uri)
        }
    }

    private fun persist(items: List<QueuedItem>) {
        val ctx = appContext ?: return
        try {
            val array = JSONArray()
            // Incognito entries stay in memory only and never reach disk history.
            val persisted = if (incognitoIds.isEmpty()) {
                items
            } else {
                items.filterNot { it.id in incognitoIds }
            }
            for (item in persisted) {
                array.put(
                    JSONObject()
                        .put("id", item.id)
                        .put("fileName", item.fileName)
                        .put("mimeType", item.mimeType)
                        .put("sizeBytes", item.sizeBytes)
                        .put("uri", item.contentUri.toString())
                        .put("status", item.status)
                )
            }

            val target = File(ctx.filesDir, QUEUE_FILE)
            val temp = File(ctx.filesDir, "$QUEUE_FILE.tmp")
            temp.writeText(array.toString())
            if (!temp.renameTo(target)) {
                target.writeText(array.toString())
                temp.delete()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not persist the queue", e)
        }
    }

    private fun readPersisted(context: Context): List<QueuedItem> {
        return try {
            val file = File(context.filesDir, QUEUE_FILE)
            if (!file.exists()) return emptyList()
            val array = JSONArray(file.readText())
            val items = ArrayList<QueuedItem>(array.length())
            for (index in 0 until array.length()) {
                val obj = array.optJSONObject(index) ?: continue
                val uri = obj.optString("uri").takeIf { it.isNotBlank() } ?: continue
                items += QueuedItem(
                    id = obj.optString("id").takeIf { it.isNotBlank() }
                        ?: java.util.UUID.randomUUID().toString(),
                    fileName = obj.optString("fileName", "file"),
                    mimeType = obj.optString("mimeType", "application/octet-stream"),
                    sizeBytes = obj.optLong("sizeBytes", 0L),
                    contentUri = Uri.parse(uri),
                    // A transfer cannot survive a restart, so nothing stays "downloading".
                    status = when (obj.optString("status")) {
                        QueuedItem.STATUS_SENT -> QueuedItem.STATUS_SENT
                        QueuedItem.STATUS_RECEIVED -> QueuedItem.STATUS_RECEIVED
                        else -> QueuedItem.STATUS_QUEUED
                    }
                )
            }
            items
        } catch (e: Exception) {
            Log.w(TAG, "Could not read the persisted queue", e)
            emptyList()
        }
    }

    private fun validateRestored(context: Context, restored: List<QueuedItem>) {
        val brokenIds = restored
            .filterNot { isReadable(context, it.contentUri) }
            .map { it.id }
            .toSet()
        if (brokenIds.isEmpty()) return

        val brokenUris = restored.filter { it.id in brokenIds }.map { it.contentUri }
        synchronized(this) {
            val stillPresent = _queue.value.any { it.id in brokenIds }
            if (!stillPresent) return
            _queue.value = _queue.value.filterNot { it.id in brokenIds }
            bump()
        }
        brokenUris.distinct().forEach { uri -> releaseResourcesIfUnused(uri) }
        Log.w(TAG, "Removed ${brokenIds.size} unreadable queue item(s) after restore")
    }

    private fun isReadable(context: Context, uri: Uri): Boolean {
        return try {
            context.contentResolver.openInputStream(uri)?.use { true } ?: false
        } catch (e: Exception) {
            Log.d(TAG, "Queue item is no longer readable: $uri")
            false
        }
    }

    private fun generatePin(): String = ThreadLocalRandom.current()
        .nextInt(1000, 10_000)
        .toString()
}
