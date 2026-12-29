package com.example.kineto.repository

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.example.kineto.discovery.ServerTileService
import com.example.kineto.model.QueuedItem
import com.example.kineto.prefs.AppPreferences
import com.example.kineto.service.ServerAuth
import com.example.kineto.transfer.UnifiedTransfers
import com.example.kineto.widget.KinetoWidgetProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.TimeUnit

/**
 * Singleton repository that owns the single source of truth for the shared file queue,
 * the shared session PIN and the server running flag.
 *
 * The Ktor service, the ViewModel and the Compose UI all run in the same process and
 * observe the same StateFlows, so they always see identical state.
 *
 * The queue is persisted to a small JSON file so it survives the activity or process
 * being killed, and shared content URIs are granted persistable read permission.
 *
 * Order: the list order is the send priority. Pending items go out top to bottom.
 * [moveToTop] lifts one pending item up to just after the active items, and it never
 * touches the item that is moving right now.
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

    /** Set when HTTPS was requested but TLS could not bind. Cleared on the next start. */
    private val _tlsError = MutableStateFlow<String?>(null)
    val tlsError: StateFlow<String?> = _tlsError.asStateFlow()

    /** When true, an active LAN send holds between chunks and no new item starts. */
    private val _paused = MutableStateFlow(false)
    val paused: StateFlow<Boolean> = _paused.asStateFlow()

    /** Shares still being read and copied from the share sheet into the queue. */
    private val _pendingImports = MutableStateFlow(0)
    val pendingImports: StateFlow<Int> = _pendingImports.asStateFlow()

    @Synchronized
    fun beginImport() {
        _pendingImports.value = _pendingImports.value + 1
    }

    @Synchronized
    fun endImport() {
        _pendingImports.value = (_pendingImports.value - 1).coerceAtLeast(0)
    }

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

    /** Removes a completed row two seconds after it shows Done. */
    private val autoClearExecutor: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "kineto-auto-clear").apply { isDaemon = true }
        }

    /** Loads the persisted queue. Safe to call more than once. */
    fun init(context: Context) {
        if (appContext != null) return
        val ctx = context.applicationContext
        appContext = ctx
        HistoryStore.init(ctx)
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
     * Adds an item to the queue and persists it. New items go to the end of the list.
     *
     * Returns false when the item is already queued, so the caller can delete a
     * freshly made outbox copy that will not be used.
     */
    @Synchronized
    fun enqueue(item: QueuedItem): Boolean {
        val duplicate = _queue.value.any {
            it.contentUri == item.contentUri &&
                (QueuedItem.isPending(it.status) || QueuedItem.isActive(it.status))
        }
        if (duplicate) return false

        val incognito = appContext?.let { AppPreferences.isIncognito(it) } ?: false
        if (incognito) {
            incognitoIds.add(item.id)
        } else {
            ioExecutor.execute { persistPermission(item.contentUri) }
        }
        _queue.value = _queue.value + item
        UnifiedTransfers.syncQueue(item)
        bump()
        return true
    }

    /** Adds or replaces one row, used for terminal internal updates. */
    @Synchronized
    fun upsert(item: QueuedItem) {
        val current = _queue.value
        _queue.value = if (current.any { it.id == item.id }) {
            current.map { if (it.id == item.id) item else it }
        } else {
            current + item
        }
        UnifiedTransfers.syncQueue(item)
        bump()
    }

    /**
     * Claims a row for an incoming upload without blindly overwriting an active or
     * completed transfer. Returns false when the id is still active, so a concurrent
     * retry cannot reset progress another request owns.
     */
    @Synchronized
    fun beginIncoming(item: QueuedItem): Boolean {
        val current = _queue.value
        val existing = current.firstOrNull { it.id == item.id }
        if (existing != null && QueuedItem.isActive(existing.status)) return false
        _queue.value = current.filterNot { it.id == item.id } + item
        UnifiedTransfers.syncQueue(item)
        bump()
        return true
    }

    /** Drops a row that failed before it ever became a real transfer. */
    @Synchronized
    fun removeFailed(id: String) {
        val item = _queue.value.firstOrNull { it.id == id } ?: return
        if (item.status != QueuedItem.STATUS_FAILED) return
        remove(id)
    }

    /** Removes a single item by ID (e.g. after it has been sent). */
    @Synchronized
    fun remove(id: String) {
        val removed = _queue.value.firstOrNull { it.id == id } ?: return
        _queue.value = _queue.value.filterNot { it.id == id }
        incognitoIds.remove(id)
        UnifiedTransfers.removeQueue(id)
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
        removed.forEach { UnifiedTransfers.removeQueue(it.id) }
        setPausedInternal(false)
        bump()
        removed.map { it.contentUri }.distinct().forEach { uri ->
            releaseResourcesIfUnused(uri)
        }
    }

    /**
     * Incognito switch-on cleanup: remove finished/failed queue rows from memory and
     * remove queue.json at once. Active and waiting transfers stay in memory only.
     */
    @Synchronized
    fun purgePersistedAndFinished(context: Context) {
        val removed = _queue.value.filter {
            QueuedItem.isCompleted(it.status) || it.status == QueuedItem.STATUS_FAILED
        }
        if (removed.isNotEmpty()) {
            val removedIds = removed.map { it.id }.toSet()
            _queue.value = _queue.value.filterNot { it.id in removedIds }
            removed.forEach {
                incognitoIds.remove(it.id)
                UnifiedTransfers.removeQueue(it.id)
            }
            if (_queue.value.isEmpty()) setPausedInternal(false)
            bump()
            removed.map { it.contentUri }.distinct().forEach { releaseResourcesIfUnused(it) }
        }
        val app = context.applicationContext
        ioExecutor.execute {
            runCatching {
                File(app.filesDir, QUEUE_FILE).delete()
                File(app.filesDir, "$QUEUE_FILE.tmp").delete()
            }
        }
    }

    /** Clears only the items that belong to one section (for example the PC list). */
    @Synchronized
    fun clearSource(source: String) {
        val removed = _queue.value.filter { it.source == source || it.shared }
        if (removed.isEmpty()) return
        _queue.value = _queue.value.filterNot { it.source == source || it.shared }
        removed.forEach {
            incognitoIds.remove(it.id)
            UnifiedTransfers.removeQueue(it.id)
        }
        if (_queue.value.isEmpty()) setPausedInternal(false)
        bump()
        removed.map { it.contentUri }.distinct().forEach { uri ->
            releaseResourcesIfUnused(uri)
        }
    }

    /** Updates one item's transfer status. Clearing the error is done by the caller. */
    @Synchronized
    fun markStatus(id: String, status: String) {
        var changed = false
        val updated = _queue.value.map { item ->
            if (item.id == id) {
                val next = item.copy(
                    status = status,
                    error = if (status == QueuedItem.STATUS_FAILED) item.error else null,
                    speedBps = 0L,
                    etaSeconds = 0L
                )
                if (next != item) {
                    changed = true
                    next
                } else {
                    item
                }
            } else {
                item
            }
        }
        if (!changed) return
        _queue.value = updated
        val changedItem = updated.firstOrNull { it.id == id }
        if (changedItem != null) UnifiedTransfers.syncQueue(changedItem)
        if (status == QueuedItem.STATUS_COMPLETED ||
            status == QueuedItem.STATUS_SENT ||
            status == QueuedItem.STATUS_RECEIVED
        ) {
            val ctx = appContext
            if (ctx != null && changedItem != null) recordHistory(ctx, changedItem, status)
            scheduleAutoClear(id)
        }
        bump()
    }

    /** Writes one finished item into the 48-hour history with its direction and link. */
    private fun recordHistory(context: Context, item: QueuedItem, status: String) {
        val direction = when {
            item.incoming || status == QueuedItem.STATUS_RECEIVED -> HistoryStore.DIR_RECEIVED
            else -> HistoryStore.DIR_SENT
        }
        val transport = if (item.source == QueuedItem.SOURCE_PC || item.pcSent) "Browser" else "Wi-Fi"
        HistoryStore.record(context, item, status, direction, transport)
    }

    /** Stores progress and live stats for an active item without touching its status. */
    @Synchronized
    fun markProgress(id: String, bytes: Long, speedBps: Long = 0L, etaSeconds: Long = 0L) {
        var changed = false
        val updated = _queue.value.map { item ->
            if (item.id == id && (item.bytesTransferred != bytes ||
                    item.speedBps != speedBps || item.etaSeconds != etaSeconds)
            ) {
                changed = true
                item.copy(
                    bytesTransferred = bytes.coerceAtLeast(0L),
                    speedBps = speedBps.coerceAtLeast(0L),
                    etaSeconds = etaSeconds.coerceAtLeast(0L)
                )
            } else {
                item
            }
        }
        if (!changed) return
        _queue.value = updated
        updated.firstOrNull { it.id == id }?.let { UnifiedTransfers.syncQueue(it) }
        revision++
        appContext?.let { KinetoWidgetProvider.requestUpdate(it) }
    }

    /** Marks one item failed with a short reason. Other items keep going. */
    @Synchronized
    fun markFailed(id: String, reason: String?) {
        val updated = _queue.value.map { item ->
            if (item.id == id) {
                item.copy(
                    status = QueuedItem.STATUS_FAILED,
                    error = reason?.takeIf { it.isNotBlank() } ?: "Transfer failed",
                    speedBps = 0L,
                    etaSeconds = 0L
                )
            } else {
                item
            }
        }
        _queue.value = updated
        updated.firstOrNull { it.id == id }?.let { UnifiedTransfers.syncQueue(it) }
        bump()
    }

    /** Marks one item completed and fills its progress to the file size. */
    @Synchronized
    fun markCompleted(id: String) {
        val updated = _queue.value.map { item ->
            if (item.id == id) {
                item.copy(
                    status = QueuedItem.STATUS_COMPLETED,
                    bytesTransferred = if (item.sizeBytes > 0L) item.sizeBytes else item.bytesTransferred,
                    error = null,
                    speedBps = 0L,
                    etaSeconds = 0L,
                    phoneSent = if (item.shared) true else item.phoneSent
                )
            } else {
                item
            }
        }
        _queue.value = updated
        val ctx = appContext
        val item = updated.firstOrNull { it.id == id }
        if (item != null) UnifiedTransfers.syncQueue(item)
        if (ctx != null && item != null) {
            recordHistory(ctx, item, QueuedItem.STATUS_COMPLETED)
        }
        scheduleAutoClear(id)
        bump()
    }

    /**
     * Finishes a PC -> phone upload that may have resumed several times. The row keeps
     * the final saved URI, then moves to History after the two-second Done state.
     */
    @Synchronized
    fun completeIncoming(
        id: String,
        fileName: String,
        mimeType: String,
        sizeBytes: Long,
        contentUri: Uri,
        previewSessionId: String? = null
    ) {
        val current = _queue.value.firstOrNull { it.id == id } ?: return
        val done = current.copy(
            fileName = fileName,
            mimeType = mimeType,
            sizeBytes = sizeBytes,
            contentUri = contentUri,
            status = QueuedItem.STATUS_COMPLETED,
            bytesTransferred = sizeBytes,
            error = null,
            speedBps = 0L,
            etaSeconds = 0L,
            incoming = true,
            partialPath = null,
            previewSessionId = previewSessionId
        )
        upsert(done)
        val ctx = appContext
        if (ctx != null) recordHistory(ctx, done, QueuedItem.STATUS_COMPLETED)
        scheduleAutoClear(id)
    }

    /** Finishes a Wi-Fi phone-to-phone receive that may have resumed several times. */
    @Synchronized
    fun completePeerReceived(
        id: String,
        fileName: String,
        mimeType: String,
        sizeBytes: Long,
        contentUri: Uri
    ) {
        val current = _queue.value.firstOrNull { it.id == id }
        val done = (current ?: QueuedItem(
            id = id,
            fileName = fileName,
            mimeType = mimeType,
            sizeBytes = sizeBytes,
            contentUri = Uri.EMPTY,
            source = QueuedItem.SOURCE_PHONE
        )).copy(
            fileName = fileName,
            mimeType = mimeType,
            sizeBytes = sizeBytes,
            contentUri = contentUri,
            status = QueuedItem.STATUS_RECEIVED,
            bytesTransferred = sizeBytes,
            error = null,
            speedBps = 0L,
            etaSeconds = 0L,
            incoming = false,
            partialPath = null,
            previewSessionId = null,
            source = QueuedItem.SOURCE_PHONE
        )
        upsert(done)
        val ctx = appContext
        if (ctx != null) recordHistory(ctx, done, QueuedItem.STATUS_RECEIVED)
        scheduleAutoClear(id)
    }

    private fun scheduleAutoClear(id: String) {
        autoClearExecutor.schedule({
            removeCompleted(id)
        }, 2L, TimeUnit.SECONDS)
    }

    @Synchronized
    private fun removeCompleted(id: String) {
        val item = _queue.value.firstOrNull { it.id == id } ?: return
        if (!QueuedItem.isCompleted(item.status)) return
        _queue.value = _queue.value.filterNot { it.id == id }
        incognitoIds.remove(id)
        UnifiedTransfers.removeQueue(id)
        bump()
    }

    /**
     * Records that a shared PC-tab item was pulled by the PC browser. The item stays in
     * the queue for the phone tab, and a history entry is written.
     */
    @Synchronized
    fun markPcSent(id: String) {
        var updatedItem: QueuedItem? = null
        val updated = _queue.value.map { item ->
            if (item.id == id && (item.shared || item.source == QueuedItem.SOURCE_PC)) {
                val next = item.copy(
                    pcSent = true,
                    status = if (QueuedItem.isCompleted(item.status)) item.status else QueuedItem.STATUS_QUEUED,
                    bytesTransferred = if (item.sizeBytes > 0L) item.sizeBytes else item.bytesTransferred,
                    speedBps = 0L,
                    etaSeconds = 0L,
                    error = null
                )
                updatedItem = next
                next
            } else {
                item
            }
        }
        val changed = updatedItem ?: return
        _queue.value = updated
        UnifiedTransfers.syncQueue(changed)
        val ctx = appContext
        if (ctx != null) recordHistory(ctx, changed, QueuedItem.STATUS_SENT)
        bump()
    }

    /** Moves a pending item back to the top of the waiting list, right after active ones. */
    @Synchronized
    fun moveToTop(id: String) {
        val list = _queue.value
        val item = list.firstOrNull { it.id == id } ?: return
        if (!QueuedItem.isPending(item.status)) return
        val without = list.filterNot { it.id == id }
        val insertAt = without.indexOfFirst { QueuedItem.isActive(it.status) }
        val index = if (insertAt < 0) 0 else insertAt + 1
        val next = without.toMutableList().apply { add(index, item) }
        if (next == list) return
        _queue.value = next
        bump()
    }

    /** Returns a failed or paused item to the waiting list at the top. */
    @Synchronized
    fun retry(id: String) {
        val list = _queue.value
        val item = list.firstOrNull { it.id == id } ?: return
        val reset = item.copy(
            status = QueuedItem.STATUS_QUEUED,
            error = null,
            // Keep the last acknowledged offset and partial file for a safe resume.
            bytesTransferred = item.bytesTransferred.coerceAtLeast(0L),
            speedBps = 0L,
            etaSeconds = 0L,
            phoneSent = if (item.shared) false else item.phoneSent
        )
        val without = list.filterNot { it.id == id }
        val insertAt = without.indexOfFirst { QueuedItem.isActive(it.status) }
        val index = if (insertAt < 0) 0 else insertAt + 1
        _queue.value = without.toMutableList().apply { add(index, reset) }
        UnifiedTransfers.syncQueue(reset)
        bump()
    }

    /** Puts a completed item back in the waiting list for another send. */
    @Synchronized
    fun requeue(id: String) {
        val list = _queue.value
        val item = list.firstOrNull { it.id == id } ?: return
        val reset = item.copy(
            status = QueuedItem.STATUS_QUEUED,
            error = null,
            bytesTransferred = 0L,
            speedBps = 0L,
            etaSeconds = 0L,
            phoneSent = if (item.shared) false else item.phoneSent,
            partialPath = null,
            previewSessionId = null
        )
        val without = list.filterNot { it.id == id }
        val insertAt = without.indexOfFirst { QueuedItem.isActive(it.status) }
        val index = if (insertAt < 0) 0 else insertAt + 1
        _queue.value = without.toMutableList().apply { add(index, reset) }
        UnifiedTransfers.syncQueue(reset)
        bump()
    }

    /** Pauses the queue and marks the active item as PAUSED. */
    @Synchronized
    fun setPaused(paused: Boolean) {
        if (!setPausedInternal(paused)) return
        bump()
    }

    private fun setPausedInternal(paused: Boolean): Boolean {
        if (_paused.value == paused) return false
        _paused.value = paused
        val active = _queue.value.map { item ->
            when {
                paused && QueuedItem.isActive(item.status) ->
                    item.copy(status = QueuedItem.STATUS_PAUSED)
                !paused && item.status == QueuedItem.STATUS_PAUSED ->
                    item.copy(status = QueuedItem.STATUS_SENDING)
                else -> item
            }
        }
        _queue.value = active
        return true
    }

    fun isPaused(): Boolean = _paused.value

    /** Replaces the session PIN with a fresh random one and returns it. */
    @Synchronized
    fun regeneratePin(): String {
        val pin = generatePin()
        _sessionPin.value = pin
        appContext?.let {
            // Rotating the PIN invalidates every browser session issued under the old PIN.
            ServerAuth.revokeAll(it)
            KinetoWidgetProvider.requestUpdate(it)
        }
        return pin
    }

    fun setTlsError(message: String?) {
        if (_tlsError.value == message) return
        _tlsError.value = message
        revision++
    }

    fun setServerRunning(running: Boolean) {
        if (_serverRunning.value == running) return
        _serverRunning.value = running
        revision++
        ServerTileService.requestRefresh(appContext)
        appContext?.let { KinetoWidgetProvider.requestUpdate(it) }
    }

    private fun bump() {
        revision++
        val snapshot = _queue.value
        ioExecutor.execute { persist(snapshot) }
        appContext?.let { KinetoWidgetProvider.requestUpdate(it) }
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
            // Incognito keeps every queue row in memory only, so nothing from the
            // private session can return after a restart.
            val incognitoNow = AppPreferences.isIncognito(ctx)
            val persisted = if (incognitoNow) {
                emptyList()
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
                        .put("bytesTransferred", item.bytesTransferred)
                        .put("error", item.error ?: JSONObject.NULL)
                        .put("source", item.source)
                        .put("speedBps", item.speedBps)
                        .put("etaSeconds", item.etaSeconds)
                        .put("shared", item.shared)
                        .put("pcSent", item.pcSent)
                        .put("phoneSent", item.phoneSent)
                        .put("incoming", item.incoming)
                        .put("partialPath", item.partialPath ?: JSONObject.NULL)
                        .put("previewSessionId", item.previewSessionId ?: JSONObject.NULL)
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
                // Keep the saved list order: it is the send priority.
                items += QueuedItem(
                    id = obj.optString("id").takeIf { it.isNotBlank() }
                        ?: java.util.UUID.randomUUID().toString(),
                    fileName = obj.optString("fileName", "file"),
                    mimeType = obj.optString("mimeType", "application/octet-stream"),
                    sizeBytes = obj.optLong("sizeBytes", 0L),
                    contentUri = Uri.parse(uri),
                    // A transfer cannot survive a restart, so active and paused items
                    // wake up as QUEUED. Finished and failed items keep their state.
                    status = when (obj.optString("status")) {
                        QueuedItem.STATUS_COMPLETED -> QueuedItem.STATUS_COMPLETED
                        QueuedItem.STATUS_SENT -> QueuedItem.STATUS_SENT
                        QueuedItem.STATUS_RECEIVED -> QueuedItem.STATUS_RECEIVED
                        QueuedItem.STATUS_FAILED -> QueuedItem.STATUS_FAILED
                        else -> QueuedItem.STATUS_QUEUED
                    },
                    bytesTransferred = obj.optLong("bytesTransferred", 0L),
                    error = obj.optString("error").takeIf {
                        it.isNotBlank() && it != "null"
                    },
                    // Older saved queues had no source; keep them in the phone section.
                    source = if (obj.optString("source") == QueuedItem.SOURCE_PC) {
                        QueuedItem.SOURCE_PC
                    } else {
                        QueuedItem.SOURCE_PHONE
                    },
                    speedBps = obj.optLong("speedBps", 0L),
                    etaSeconds = obj.optLong("etaSeconds", 0L),
                    shared = obj.optBoolean("shared", false),
                    pcSent = obj.optBoolean("pcSent", false),
                    phoneSent = obj.optBoolean("phoneSent", false),
                    incoming = obj.optBoolean("incoming", false),
                    partialPath = obj.optString("partialPath").takeIf {
                        it.isNotBlank() && it != "null"
                    },
                    previewSessionId = obj.optString("previewSessionId").takeIf {
                        it.isNotBlank() && it != "null"
                    }
                )
            }
            // Preview sessions are cache-only; drop any legacy persisted preview rows.
            items.filter { it.previewSessionId == null }
        } catch (e: Exception) {
            Log.w(TAG, "Could not read the persisted queue", e)
            emptyList()
        }
    }

    /**
     * Checks transfer rows against the real files after a refresh. A finished row
     * whose saved file is missing or empty, or a waiting row whose source is gone,
     * becomes FAILED with a reason. Active rows are left alone. Returns the changed count.
     */
    @Synchronized
    fun reconcileWithFiles(context: Context): Int {
        val app = context.applicationContext
        var changed = 0
        val updated = _queue.value.map { item ->
            if (QueuedItem.isActive(item.status)) return@map item
            val finished = QueuedItem.isCompleted(item.status)
            val waiting = QueuedItem.isPending(item.status)
            if (!finished && !waiting) return@map item
            if (isFileNonEmpty(app, item.contentUri)) return@map item
            changed++
            item.copy(
                status = QueuedItem.STATUS_FAILED,
                error = if (finished) {
                    "Saved file is missing on this phone."
                } else {
                    "Source file is no longer readable."
                },
                speedBps = 0L,
                etaSeconds = 0L
            )
        }
        if (changed > 0) {
            _queue.value = updated
            bump()
        }
        return changed
    }

    private fun isFileNonEmpty(context: Context, uri: Uri): Boolean = try {
        when (uri.scheme?.lowercase()) {
            "file" -> {
                val file = uri.path?.let { File(it) }
                file != null && file.exists() && file.length() > 0L
            }
            "content", "android.resource" -> {
                var size = -1L
                runCatching {
                    context.contentResolver.query(
                        uri,
                        arrayOf(OpenableColumns.SIZE),
                        null,
                        null,
                        null
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                            if (index >= 0 && !cursor.isNull(index)) size = cursor.getLong(index)
                        }
                    }
                }
                val readable = runCatching {
                    context.contentResolver.openInputStream(uri)?.use { true } ?: false
                }.getOrDefault(false)
                readable && size != 0L
            }
            else -> true
        }
    } catch (_: Exception) {
        false
    }

    private fun validateRestored(context: Context, restored: List<QueuedItem>) {
        // A completed receipt stays even if the provider now refuses access; only
        // waiting items are dropped when their source is gone.
        val brokenIds = restored
            .filter { QueuedItem.isPending(it.status) || QueuedItem.isActive(it.status) }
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
