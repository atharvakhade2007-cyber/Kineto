package com.example.kineto.service

import android.content.Context
import android.util.Log
import com.example.kineto.transfer.ByteRange
import com.example.kineto.transfer.PreviewChunkCache
import com.example.kineto.transfer.PromptTtl
import com.example.kineto.transfer.TransferFormat
import com.example.kineto.transfer.TransferRateWindow
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.header
import io.ktor.server.response.header
import io.ktor.server.response.respondOutputStream
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.net.ServerSocket
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** An incoming PC video waiting for the phone user to choose Download or Play. */
data class VideoPrompt(
    val id: String,
    val name: String,
    val sizeBytes: Long,
    val mimeType: String
)

/** Live state of a video preview streaming from the PC browser to the phone player. */
data class ActiveVideoPlayback(
    val id: String,
    val name: String,
    val mimeType: String,
    val totalBytes: Long,
    val mode: String,
    val url: String,
    val bytes: Long,
    val speedBps: Long,
    val etaSeconds: Long,
    val complete: Boolean,
    val bufferingAhead: Boolean,
    val failed: Boolean = false,
    val disconnected: Boolean = false
)

/** Events pushed to the PC browser tab that owns the local File being previewed. */
sealed class StreamSourceEvent {
    data class Request(
        val sessionId: String,
        val requestId: String,
        val start: Long,
        val end: Long,
        val length: Int
    ) : StreamSourceEvent()

    data class Closed(val sessionId: String) : StreamSourceEvent()
}

/** Handle for one live SSE source registration (a PC browser tab). */
class SourceAttachment internal constructor(
    val token: Long,
    val events: Channel<StreamSourceEvent>
)

enum class ChunkResult { ACCEPTED, UNKNOWN_SESSION, STALE_REQUEST, INVALID_CHUNK }

/**
 * Coordinates the PC -> phone video prompt and a local loopback HTTP Range proxy.
 *
 * Preview is copy-free: the PC browser keeps the selected File in memory and answers
 * byte-slice requests pushed over its existing SSE channel. The phone keeps only a
 * bounded in-memory chunk cache per session (no `.part` file, no cache directory, no
 * Downloads/MediaStore/queue/History entry). Seek requests ask the PC for the needed
 * chunks on demand, which means a far seek never reads earlier bytes and never writes
 * bytes to either device.
 */
object VideoTransferCoordinator {

    private const val TAG = "VideoTransferCoordinator"
    private const val PUBLISH_INTERVAL_MS = 180L
    private const val SESSION_TTL_MS = 10 * 60_000L
    private const val CHUNK_TIMEOUT_MS = 20_000L
    private const val SOURCE_DISCONNECTED = "source device disconnected"
    private const val MAX_PENDING_CHUNKS = PreviewChunkCache.DEFAULT_MAX_PENDING_CHUNKS

    class SessionHandle(
        val id: String,
        val mode: String,
        val url: String
    )

    private data class PendingChunk(
        val requestId: String,
        val chunkIndex: Long,
        val start: Long,
        val end: Long,
        val length: Int
    )

    private class Session(
        val id: String,
        val name: String,
        val mimeType: String,
        val totalBytes: Long,
        val sourceId: String,
        val mode: String,
        val url: String
    ) {
        val lock = Object()
        val cache = PreviewChunkCache(totalBytes)
        val pendingById = HashMap<String, PendingChunk>()
        val pendingByChunk = HashMap<Long, String>()
        var failed: Boolean = false
        var failedReason: String? = null
        var disconnected: Boolean = false
        var closedBySource: Boolean = false
        var complete: Boolean = false
        var bufferingAhead: Boolean = false
        var speedBps: Long = 0L
        var etaSeconds: Long = 0L
        val rate = TransferRateWindow()
        var lastPublishAt: Long = 0L
        val startedAt: Long = System.currentTimeMillis()
        var lastTouchedAt: Long = startedAt

        /** Set when the user closes the player, so progress ticks cannot re-open it. */
        @Volatile
        var dismissed: Boolean = false
    }

    private class SourceLink(
        val token: Long,
        val events: Channel<StreamSourceEvent>
    )

    private val _prompt = MutableStateFlow<VideoPrompt?>(null)
    val prompt: StateFlow<VideoPrompt?> = _prompt.asStateFlow()

    private val _playback = MutableStateFlow<ActiveVideoPlayback?>(null)
    val playback: StateFlow<ActiveVideoPlayback?> = _playback.asStateFlow()

    private val promptLock = Any()
    private val promptQueue = ArrayDeque<VideoPrompt>()
    private val promptIds = ConcurrentHashMap.newKeySet<String>()
    private val promptAt = ConcurrentHashMap<String, Long>()
    private val decisions = ConcurrentHashMap<String, String>()
    private val decisionAt = ConcurrentHashMap<String, Long>()

    private val sessions = ConcurrentHashMap<String, Session>()
    private val sessionLock = Any()

    private val sourceLock = Any()
    private val sourceLinks = ConcurrentHashMap<String, SourceLink>()
    private val retiredSources = ConcurrentHashMap.newKeySet<String>()
    private val sourceSeq = AtomicLong(0L)

    @Volatile
    private var server: Any? = null

    @Volatile
    private var serverPort: Int = 0

    // ------------------------------------------------------------ prompt flow

    fun ask(name: String, sizeBytes: Long, mimeType: String): String {
        prunePrompts()
        pruneSessions(System.currentTimeMillis())
        val id = UUID.randomUUID().toString()
        val item = VideoPrompt(
            id = id,
            name = name,
            sizeBytes = sizeBytes.coerceAtLeast(0L),
            mimeType = mimeType
        )
        val now = System.currentTimeMillis()
        synchronized(promptLock) {
            promptQueue.addLast(item)
            promptIds.add(id)
            promptAt[id] = now
            _prompt.value = promptQueue.firstOrNull()
        }
        return id
    }

    /**
     * Returns "pending", "download", "stream", "decline", or null for an unknown or
     * expired id. Pending prompts expire after [PromptTtl.PENDING_TTL_MS] and settled
     * decisions after [PromptTtl.DECISION_TTL_MS], so the PC cannot act on a stale offer.
     */
    fun stateOf(id: String): String? {
        val now = System.currentTimeMillis()
        val decision = decisions[id]
        if (decision != null) {
            val at = decisionAt[id] ?: now
            if (PromptTtl.isExpired(decision, at, now)) {
                decisions.remove(id)
                decisionAt.remove(id)
                promptIds.remove(id)
                promptAt.remove(id)
                return null
            }
            return decision
        }
        if (id !in promptIds) return null
        val at = promptAt[id] ?: now
        if (PromptTtl.isExpired("pending", at, now)) {
            expirePrompt(id)
            return null
        }
        return "pending"
    }

    fun decide(id: String, choice: String) {
        val value = when (choice) {
            "download" -> "download"
            "stream" -> "stream"
            else -> "decline"
        }
        decisions[id] = value
        decisionAt[id] = System.currentTimeMillis()
        synchronized(promptLock) {
            promptQueue.removeAll { it.id == id }
            _prompt.value = promptQueue.firstOrNull()
        }
    }

    private fun expirePrompt(id: String) {
        promptIds.remove(id)
        promptAt.remove(id)
        decisions.remove(id)
        decisionAt.remove(id)
        synchronized(promptLock) {
            promptQueue.removeAll { it.id == id }
            _prompt.value = promptQueue.firstOrNull()
        }
    }

    private fun prunePrompts() {
        val now = System.currentTimeMillis()
        promptIds.toList().forEach { id ->
            val decision = decisions[id]
            if (decision != null) {
                val at = decisionAt[id] ?: now
                if (PromptTtl.isExpired(decision, at, now)) expirePrompt(id)
            } else {
                val at = promptAt[id] ?: now
                if (PromptTtl.isExpired("pending", at, now)) expirePrompt(id)
            }
        }
    }

    // ----------------------------------------------------------- source channel

    /**
     * Registers a PC browser tab's SSE channel. Reconnecting with the same source id
     * clears a transient disconnected state and replays outstanding chunk requests, so
     * a short network drop resumes without losing the preview.
     */
    fun attachSource(sourceId: String): SourceAttachment {
        val token = sourceSeq.incrementAndGet()
        val channel = Channel<StreamSourceEvent>(Channel.UNLIMITED)
        synchronized(sourceLock) {
            val previous = sourceLinks.put(sourceId, SourceLink(token, channel))
            if (previous != null) runCatching { previous.events.close() }
        }
        val retired = retiredSources.contains(sourceId)
        val pendingEvents = ArrayList<StreamSourceEvent>()
        val now = System.currentTimeMillis()
        sessions.values.forEach { session ->
            if (session.sourceId != sourceId) return@forEach
            synchronized(session.lock) {
                if (!retired) {
                    session.disconnected = false
                    session.lastTouchedAt = now
                    if (!session.closedBySource && !session.failed) {
                        session.pendingById.values.forEach { pending ->
                            pendingEvents.add(
                                StreamSourceEvent.Request(
                                    sessionId = session.id,
                                    requestId = pending.requestId,
                                    start = pending.start,
                                    end = pending.end,
                                    length = pending.length
                                )
                            )
                        }
                    }
                }
            }
            publish(session)
        }
        pendingEvents.forEach { channel.trySend(it) }
        return SourceAttachment(token, channel)
    }

    /** Called when the tab's SSE writer ends (tab closed, connection lost, server stop). */
    fun detachSource(sourceId: String, token: Long) {
        val removed = synchronized(sourceLock) {
            val link = sourceLinks[sourceId]
            if (link != null && link.token == token) {
                sourceLinks.remove(sourceId)
                runCatching { link.events.close() }
                true
            } else {
                false
            }
        }
        if (removed) markSourceDisconnected(sourceId, closedBySource = false)
    }

    /**
     * Called by the pagehide/beforeunload beacon. The browser tab is gone and its File
     * reference is no longer available even if the SSE close has not fired yet.
     */
    fun closeSource(sourceId: String) {
        if (sourceId.isBlank()) return
        synchronized(sourceLock) {
            retiredSources.add(sourceId)
            sourceLinks.remove(sourceId)?.let { runCatching { it.events.close() } }
        }
        markSourceDisconnected(sourceId, closedBySource = true)
    }

    private fun markSourceDisconnected(sourceId: String, closedBySource: Boolean) {
        val now = System.currentTimeMillis()
        sessions.values.forEach { session ->
            if (session.sourceId != sourceId) return@forEach
            synchronized(session.lock) {
                session.disconnected = true
                session.bufferingAhead = false
                session.lastTouchedAt = now
                if (closedBySource) {
                    session.closedBySource = true
                    clearPendingLocked(session)
                }
            }
            publish(session)
        }
    }

    private fun emitToSource(sourceId: String, event: StreamSourceEvent) {
        val channel = synchronized(sourceLock) { sourceLinks[sourceId]?.events } ?: return
        channel.trySend(event)
    }

    // ----------------------------------------------------------- local proxy

    /**
     * Starts a copy-free preview session. Only metadata is stored; the file itself
     * stays on the PC and is requested slice-by-slice through [onChunk].
     */
    fun beginSession(
        name: String,
        mimeType: String,
        totalBytes: Long,
        mode: String,
        sourceId: String
    ): SessionHandle? {
        if (totalBytes <= 0L || sourceId.isBlank()) return null
        return try {
            ensureServer()
            val now = System.currentTimeMillis()
            pruneSessions(now)
            val id = UUID.randomUUID().toString()
            val url = "http://127.0.0.1:$serverPort/stream/$id"
            val session = Session(id, name, mimeType, totalBytes, sourceId, mode, url)
            // Only one preview player is shown at a time. Replacing an older open
            // preview closes that stream session (and tells its PC tab) without
            // touching any Download upload/queue row.
            val previousOpenId = synchronized(sessionLock) {
                val current = _playback.value?.id
                if (current != null && current != id && sessions.containsKey(current)) current else null
            }
            if (previousOpenId != null) {
                val old = sessions.remove(previousOpenId)
                if (old != null) {
                    old.dismissed = true
                    synchronized(old.lock) { clearPendingLocked(old) }
                    emitToSource(old.sourceId, StreamSourceEvent.Closed(old.id))
                }
            }
            sessions[id] = session
            synchronized(sessionLock) {
                _playback.value = snapshot(session)
            }
            SessionHandle(id, mode, url)
        } catch (e: Exception) {
            Log.w(TAG, "Could not start video session", e)
            null
        }
    }

    /**
     * Stores one browser-sent slice. The chunk must match an outstanding request for
     * the session and have the expected byte length, so stale or corrupt slices cannot
     * enter the playback cache.
     */
    fun onChunk(sessionId: String, requestId: String, offset: Long, data: ByteArray): ChunkResult {
        val session = sessions[sessionId] ?: return ChunkResult.UNKNOWN_SESSION
        var publishNeeded = false
        val result = synchronized(session.lock) {
            if (session.closedBySource) return@synchronized ChunkResult.STALE_REQUEST
            val pending = session.pendingById[requestId] ?: return@synchronized ChunkResult.STALE_REQUEST
            if (pending.start != offset || pending.length != data.size) {
                return@synchronized ChunkResult.INVALID_CHUNK
            }
            if (!session.cache.put(pending.chunkIndex, data)) {
                return@synchronized ChunkResult.INVALID_CHUNK
            }
            session.pendingById.remove(requestId)
            session.pendingByChunk.remove(pending.chunkIndex)
            val now = System.currentTimeMillis()
            val speed = session.rate.add(now, session.cache.fetchedBytes)
            session.lastTouchedAt = now
            session.complete = session.cache.isComplete
            if (session.complete) {
                session.speedBps = 0L
                session.etaSeconds = 0L
            } else {
                session.speedBps = speed
                session.etaSeconds = TransferFormat.etaSeconds(
                    (session.totalBytes - session.cache.fetchedBytes).coerceAtLeast(0L),
                    speed
                ) ?: 0L
            }
            if (now - session.lastPublishAt >= PUBLISH_INTERVAL_MS ||
                session.complete || session.pendingById.isEmpty()
            ) {
                session.lastPublishAt = now
                publishNeeded = true
            }
            ChunkResult.ACCEPTED
        }
        if (publishNeeded) publish(session)
        return result
    }

    /**
     * Closes only the preview player/session. Any active Download of the same file
     * uses the separate upload/queue path and is never touched here. The PC tab is
     * told the preview ended so its item stays available for a fresh Preview later.
     */
    fun dismissPlayback(id: String?) {
        val target = id ?: _playback.value?.id
        val session = target?.let { sessions.remove(it) }
        if (target == null) {
            synchronized(sessionLock) { _playback.value = null }
            pruneSessions(System.currentTimeMillis())
            return
        }
        synchronized(sessionLock) {
            if (_playback.value?.id == target) _playback.value = null
        }
        if (session != null) {
            session.dismissed = true
            synchronized(session.lock) {
                clearPendingLocked(session)
                session.bufferingAhead = false
            }
            emitToSource(session.sourceId, StreamSourceEvent.Closed(session.id))
        }
        pruneSessions(System.currentTimeMillis())
    }

    /** Re-opens Preview for a session that is still live (legacy helper). */
    fun showPlayback(id: String): Boolean {
        val session = sessions[id] ?: return false
        session.dismissed = false
        session.lastTouchedAt = System.currentTimeMillis()
        synchronized(sessionLock) {
            _playback.value = snapshot(session)
        }
        return true
    }

    /**
     * Retries a buffering/disconnected/failed preview. Succeeds only while the PC tab
     * is still connected for this session; a genuinely closed tab stays disconnected.
     */
    fun retryPlayback(id: String): Boolean {
        val session = sessions[id] ?: return false
        val connected = synchronized(sourceLock) {
            sourceLinks.containsKey(session.sourceId) && !retiredSources.contains(session.sourceId)
        }
        if (!connected) {
            var publishNeeded = false
            synchronized(session.lock) {
                if (!session.disconnected) {
                    session.disconnected = true
                    publishNeeded = true
                }
            }
            if (publishNeeded) publish(session)
            return false
        }
        synchronized(session.lock) {
            session.failed = false
            session.failedReason = null
            session.disconnected = false
            session.bufferingAhead = false
            session.lastTouchedAt = System.currentTimeMillis()
            session.rate.reset()
            session.speedBps = 0L
            session.etaSeconds = 0L
            clearPendingLocked(session)
        }
        publish(session)
        return true
    }

    /** Deletes expired sessions and retired-source bookkeeping. */
    @Synchronized
    private fun pruneSessions(now: Long): Int {
        var removed = 0
        val expired = sessions.values.filter { now - it.lastTouchedAt > SESSION_TTL_MS }
        expired.forEach { session ->
            if (sessions.remove(session.id, session)) {
                removed++
                session.dismissed = true
                synchronized(session.lock) { clearPendingLocked(session) }
                emitToSource(session.sourceId, StreamSourceEvent.Closed(session.id))
                synchronized(sessionLock) {
                    if (_playback.value?.id == session.id) _playback.value = null
                }
            }
        }
        if (expired.isNotEmpty()) {
            val liveSources = sessions.values.map { it.sourceId }.toSet()
            synchronized(sourceLock) { retiredSources.retainAll(liveSources) }
        }
        return removed
    }

    /** Reconciles live video sessions with source state. Returns the changed count. */
    @Suppress("UNUSED_PARAMETER")
    @Synchronized
    fun reconcile(context: Context): Int {
        val now = System.currentTimeMillis()
        val changed = pruneSessions(now)
        sessions.values.forEach { session ->
            val retired = retiredSources.contains(session.sourceId)
            if (!retired) return@forEach
            var publishNeeded = false
            synchronized(session.lock) {
                if (!session.disconnected) {
                    session.disconnected = true
                    publishNeeded = true
                }
            }
            if (publishNeeded) publish(session)
        }
        return changed
    }

    @Suppress("UNUSED_PARAMETER")
    fun cleanup(context: Context? = null) {
        pruneSessions(System.currentTimeMillis())
    }

    fun isPlaybackOpen(id: String): Boolean = sessions.containsKey(id)

    private fun clearPendingLocked(session: Session) {
        session.pendingById.clear()
        session.pendingByChunk.clear()
    }

    private fun snapshot(session: Session): ActiveVideoPlayback {
        synchronized(session.lock) {
            return ActiveVideoPlayback(
                id = session.id,
                name = session.name,
                mimeType = session.mimeType,
                totalBytes = session.totalBytes,
                mode = session.mode,
                url = session.url,
                bytes = session.cache.fetchedBytes,
                speedBps = session.speedBps,
                etaSeconds = session.etaSeconds,
                complete = session.complete,
                bufferingAhead = session.bufferingAhead,
                failed = session.failed,
                disconnected = session.disconnected
            )
        }
    }

    private fun publish(session: Session) {
        // Refresh only a player that is already open for this session. A closed or
        // dismissed preview stays closed: progress must never re-open it on its own.
        if (session.dismissed) return
        val value = snapshot(session)
        synchronized(sessionLock) {
            if (_playback.value?.id == session.id) _playback.value = value
        }
    }

    @Synchronized
    private fun ensureServer() {
        if (server != null) return
        val port = ServerSocket(0).use { it.localPort }
        val instance = embeddedServer(CIO, host = "127.0.0.1", port = port) {
            routing {
                get("/stream/{id}") { serveRange(call) }
            }
        }
        instance.start(wait = false)
        server = instance
        serverPort = port
        Log.d(TAG, "Local video proxy on 127.0.0.1:$port")
    }

    private suspend fun serveRange(call: ApplicationCall) {
        val id = call.parameters["id"].orEmpty()
        val session = sessions[id]
        if (session == null) {
            call.respondText("Not found", status = HttpStatusCode.NotFound)
            return
        }
        val total = session.totalBytes
        if (total <= 0L) {
            call.respondText("Not ready", status = HttpStatusCode.NotFound)
            return
        }
        session.lastTouchedAt = System.currentTimeMillis()
        val failedReason = synchronized(session.lock) {
            when {
                session.failed -> session.failedReason ?: "The preview stream stopped."
                session.closedBySource -> SOURCE_DISCONNECTED
                else -> null
            }
        }
        if (failedReason != null) {
            call.respondText(failedReason, status = HttpStatusCode.ServiceUnavailable)
            return
        }
        val rangeHeader = call.request.header(HttpHeaders.Range)
        val range = ByteRange.parse(rangeHeader, total)
        if (range == null && !rangeHeader.isNullOrBlank()) {
            // Only a genuinely out-of-bounds range (start >= total) is a 416. A start
            // past the bytes fetched so far is handled below by buffering/requesting
            // the needed chunks from the source while the stream is still live.
            call.response.header(HttpHeaders.ContentRange, "bytes */$total")
            call.respondText(
                "That byte range is not in this file.",
                status = HttpStatusCode.RequestedRangeNotSatisfiable
            )
            return
        }
        val start = range?.first ?: 0L
        val end = range?.second ?: (total - 1L)
        val length = end - start + 1L

        // Wait for the first needed chunk before committing 206 headers so a timeout
        // can still answer with a clean 503 (the player shows Retry, never exits).
        val firstChunkIndex = start / session.cache.chunkSize.toLong()
        val firstChunk = awaitChunk(session, firstChunkIndex)
        if (firstChunk == null) {
            val reason = synchronized(session.lock) {
                when {
                    session.closedBySource || session.disconnected -> SOURCE_DISCONNECTED
                    session.failedReason != null -> session.failedReason
                    else -> "The preview stream is not available."
                }
            }
            call.respondText(reason ?: SOURCE_DISCONNECTED, status = HttpStatusCode.ServiceUnavailable)
            return
        }

        call.response.header(HttpHeaders.AcceptRanges, "bytes")
        call.response.header(HttpHeaders.CacheControl, "no-store")
        call.response.header(
            HttpHeaders.ContentDisposition,
            "inline; filename=\"${session.name.replace("\"", "_")}\""
        )
        if (range != null) {
            call.response.header(HttpHeaders.ContentRange, "bytes $start-$end/$total")
        }
        val contentType = try {
            ContentType.parse(session.mimeType)
        } catch (e: Exception) {
            ContentType.Application.OctetStream
        }
        val status = if (range == null) HttpStatusCode.OK else HttpStatusCode.PartialContent
        try {
            call.respondOutputStream(
                contentType = contentType,
                status = status,
                contentLength = length
            ) {
                val output = this
                withContext(Dispatchers.IO) {
                    var position = start
                    var lastTouchAt = System.currentTimeMillis()
                    try {
                        while (position <= end) {
                            val now = System.currentTimeMillis()
                            if (now - lastTouchAt >= 5_000L) {
                                lastTouchAt = now
                                session.lastTouchedAt = now
                            }
                            val chunkIndex = position / session.cache.chunkSize.toLong()
                            val chunk = awaitChunk(session, chunkIndex)
                            if (chunk == null) break
                            val chunkStart = session.cache.chunkStart(chunkIndex)
                            val inChunk = (position - chunkStart).toInt()
                            if (inChunk < 0 || inChunk >= chunk.size) break
                            val want = minOf(
                                (chunk.size - inChunk).toLong(),
                                end - position + 1L
                            ).toInt()
                            output.write(chunk, inChunk, want)
                            position += want
                            clearBuffering(session)
                            // Ask for a bounded read-ahead window past the new position.
                            val events = ArrayList<StreamSourceEvent>()
                            synchronized(session.lock) {
                                requestWindowLocked(session, position.coerceAtMost(total - 1L), events)
                            }
                            events.forEach { emitToSource(session.sourceId, it) }
                        }
                        output.flush()
                    } catch (e: Exception) {
                        Log.d(TAG, "Video stream ended: ${e.message}")
                    } finally {
                        clearBuffering(session)
                    }
                }
            }
        } catch (e: Exception) {
            Log.d(TAG, "Video stream ended: ${e.message}")
        }
    }

    /**
     * Waits for one chunk from the bounded in-memory cache, requesting it (and a small
     * read-ahead window) from the PC browser when missing. While waiting the playback
     * state publishes `bufferingAhead` so the phone shows "Buffering ahead...". A chunk
     * that does not arrive within [CHUNK_TIMEOUT_MS] marks the session failed with a
     * Retry path; it never produces a premature 416.
     */
    private suspend fun awaitChunk(session: Session, chunkIndex: Long): ByteArray? {
        val deadline = System.currentTimeMillis() + CHUNK_TIMEOUT_MS
        while (true) {
            val events = ArrayList<StreamSourceEvent>()
            var startBuffering = false
            var terminal = false
            val chunk: ByteArray? = synchronized(session.lock) {
                if (session.dismissed || session.failed || session.closedBySource) {
                    terminal = true
                    return@synchronized null
                }
                val cached = session.cache.get(chunkIndex)
                if (cached != null) {
                    session.lastTouchedAt = System.currentTimeMillis()
                    return@synchronized cached
                }
                val position = session.cache.chunkStart(chunkIndex)
                    .coerceAtMost(session.totalBytes - 1L)
                requestWindowLocked(session, position, events)
                if (!session.bufferingAhead) {
                    session.bufferingAhead = true
                    startBuffering = true
                }
                null
            }
            events.forEach { emitToSource(session.sourceId, it) }
            if (chunk != null) return chunk
            if (terminal) return null
            if (startBuffering) {
                publish(session)
            }
            if (System.currentTimeMillis() >= deadline) {
                var publishNeeded = false
                synchronized(session.lock) {
                    if (!session.failed && !session.dismissed && !session.closedBySource) {
                        session.failed = true
                        session.failedReason = "The PC stopped responding while streaming."
                        session.bufferingAhead = false
                        clearPendingLocked(session)
                        publishNeeded = true
                    }
                }
                if (publishNeeded) publish(session)
                return null
            }
            delay(40L)
        }
    }

    private fun clearBuffering(session: Session) {
        var changed = false
        synchronized(session.lock) {
            if (session.bufferingAhead) {
                session.bufferingAhead = false
                changed = true
            }
        }
        if (changed) publish(session)
    }

    /** Must be called while holding [Session.lock]. */
    private fun requestWindowLocked(
        session: Session,
        position: Long,
        events: MutableList<StreamSourceEvent>
    ) {
        val indices = session.cache.readAheadIndices(
            position,
            PreviewChunkCache.DEFAULT_READ_AHEAD_BYTES
        )
        if (indices.isEmpty()) return
        val needed = position / session.cache.chunkSize.toLong()
        for (index in indices) {
            if (session.cache.contains(index) || session.pendingByChunk.containsKey(index)) continue
            if (session.pendingById.size >= MAX_PENDING_CHUNKS && index != needed) break
            val start = session.cache.chunkStart(index)
            val endExclusive = session.cache.chunkEndExclusive(index)
            val length = (endExclusive - start).toInt()
            if (length <= 0) continue
            val requestId = UUID.randomUUID().toString()
            val pending = PendingChunk(
                requestId = requestId,
                chunkIndex = index,
                start = start,
                end = endExclusive - 1L,
                length = length
            )
            session.pendingById[requestId] = pending
            session.pendingByChunk[index] = requestId
            events.add(
                StreamSourceEvent.Request(
                    sessionId = session.id,
                    requestId = requestId,
                    start = pending.start,
                    end = pending.end,
                    length = pending.length
                )
            )
        }
    }
}
