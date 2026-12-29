package com.example.kineto.service

import android.content.Context
import android.net.Uri
import android.util.Log
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.header
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.server.response.respondOutputStream
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import com.example.kineto.transfer.ByteRange
import com.example.kineto.transfer.PromptTtl
import com.example.kineto.transfer.TransferFormat
import com.example.kineto.transfer.TransferRateWindow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.net.ServerSocket
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** An incoming PC video waiting for the phone user to choose Download or Play. */
data class VideoPrompt(
    val id: String,
    val name: String,
    val sizeBytes: Long,
    val mimeType: String
)

/** Live state of a video that is streaming to the phone while bytes are still arriving. */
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
    val failed: Boolean = false
)

/**
 * Coordinates the PC -> phone video prompt and a local loopback HTTP Range proxy.
 *
 * The proxy serves a growing temp `.part` file with HTTP 206 Partial Content, so the phone
 * player can start at once and seek. A seek past the written bytes waits for more data and
 * publishes `bufferingAhead`, which the player shows as "Buffering ahead...".
 */
object VideoTransferCoordinator {

    private const val TAG = "VideoTransferCoordinator"
    private const val PUBLISH_INTERVAL_MS = 180L
    private const val SESSION_TTL_MS = 10 * 60_000L

    class SessionHandle(
        val id: String,
        val file: File,
        val mode: String,
        val url: String
    )

    private class Session(
        val id: String,
        val name: String,
        val mimeType: String,
        val totalBytes: Long,
        val file: File,
        val mode: String,
        val url: String
    ) {
        val lock = Object()
        var written: Long = 0L
        var complete: Boolean = false
        var failed: Boolean = false
        var bufferingAhead: Boolean = false
        var speedBps: Long = 0L
        var etaSeconds: Long = 0L
        var startedAt: Long = System.currentTimeMillis()
        val rate = TransferRateWindow()
        var lastPublishAt: Long = 0L
        var lastTouchedAt: Long = startedAt
        var bytesAtComplete: Long = -1L

        /** Set when the user closes the player, so progress ticks cannot re-open it. */
        @Volatile
        var dismissed: Boolean = false
    }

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

    @Volatile
    private var server: Any? = null

    @Volatile
    private var serverPort: Int = 0

    @Volatile
    private var appContextForCache: Context? = null

    // ------------------------------------------------------------ prompt flow

    fun ask(name: String, sizeBytes: Long, mimeType: String): String {
        prunePrompts()
        pruneSessions(System.currentTimeMillis(), null)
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

    // ----------------------------------------------------------- local proxy

    fun beginSession(
        context: Context,
        name: String,
        mimeType: String,
        totalBytes: Long,
        mode: String
    ): SessionHandle? {
        return try {
            ensureServer()
            val now = System.currentTimeMillis()
            pruneSessions(now, context)
            val id = UUID.randomUUID().toString()
            val dir = File(context.applicationContext.cacheDir, "video_streams").apply { mkdirs() }
            val file = File(dir, "$id.part")
            // Create the temp file before the player can request it from the proxy.
            if (!file.exists()) file.createNewFile()
            val url = "http://127.0.0.1:$serverPort/stream/$id"
            val session = Session(id, name, mimeType, totalBytes, file, mode, url)
            sessions[id] = session
            synchronized(sessionLock) {
                _playback.value = snapshot(session)
            }
            SessionHandle(id, file, mode, url)
        } catch (e: Exception) {
            Log.w(TAG, "Could not start video session", e)
            null
        }
    }

    /** Called while bytes are written to the session file. Publishes at most every ~180 ms. */
    fun onBytes(id: String, written: Long) {
        val session = sessions[id] ?: return
        val now = System.currentTimeMillis()
        synchronized(session.lock) {
            session.written = written
            session.lastTouchedAt = now
            val speed = session.rate.add(now, written)
            session.speedBps = speed
            session.etaSeconds = TransferFormat.etaSeconds(
                (session.totalBytes - written).coerceAtLeast(0L),
                speed
            ) ?: 0L
            if (now - session.lastPublishAt < PUBLISH_INTERVAL_MS && !session.complete) return
            session.lastPublishAt = now
        }
        publish(session)
    }

    fun complete(id: String, success: Boolean, written: Long) {
        val session = sessions[id] ?: return
        val finished = written
        synchronized(session.lock) {
            session.written = finished
            session.complete = success
            session.failed = !success
            session.bytesAtComplete = if (success) finished else -1L
            session.lastTouchedAt = System.currentTimeMillis()
            session.rate.reset()
            if (success) {
                session.speedBps = 0L
                session.etaSeconds = 0L
                session.bufferingAhead = false
            }
        }
        publish(session)
    }

    /**
     * Closes only the player view. An active upload keeps writing its .part file, so a
     * Close, Retry or player error can never abort or fail the transfer. A completed
     * stream-only session stays available for Preview again until its TTL expires.
     */
    fun dismissPlayback(id: String?) {
        val target = id ?: _playback.value?.id
        val session = target?.let { sessions[it] }
        // Clear the preview state first, and mark the session closed, so later progress
        // ticks or recomposition can never throw the user back onto the player.
        if (session != null) session.dismissed = true
        synchronized(sessionLock) {
            if (target == null || _playback.value?.id == target) {
                _playback.value = null
            }
        }
        if (session != null) {
            session.lastTouchedAt = System.currentTimeMillis()
            val remove = synchronized(session.lock) {
                (session.complete && session.mode == "download") || session.failed
            }
            if (remove) {
                sessions.remove(target, session)
                runCatching { session.file.delete() }
            }
        }
        pruneSessions(System.currentTimeMillis(), appContextForCache)
    }

    /** Re-opens Preview for a session whose player was closed earlier. */
    fun showPlayback(id: String): Boolean {
        val session = sessions[id] ?: return false
        session.dismissed = false
        session.lastTouchedAt = System.currentTimeMillis()
        synchronized(sessionLock) {
            _playback.value = snapshot(session)
        }
        return true
    }

    /** Local .part file for a live session, used by the external-player fallback. */
    fun sessionFile(id: String): File? = sessions[id]?.file

    /** Deletes expired sessions and any `.part` file that no live session owns. */
    @Synchronized
    private fun pruneSessions(now: Long, context: Context?) {
        if (context != null) appContextForCache = context.applicationContext
        val expired = sessions.entries.filter { entry ->
            now - entry.value.lastTouchedAt > SESSION_TTL_MS
        }
        expired.forEach { (id, session) ->
            sessions.remove(id)
            runCatching { session.file.delete() }
        }
        val openId = _playback.value?.id
        if (openId != null && sessions[openId] == null) {
            // The open session expired: close the player. Never auto-open another one.
            synchronized(sessionLock) { _playback.value = null }
        }
        val app = context?.applicationContext ?: appContextForCache ?: return
        val dir = File(app.cacheDir, "video_streams")
        val activeNames = sessions.keys.map { "$it.part" }.toSet()
        dir.listFiles()?.forEach { file ->
            if (file.name.endsWith(".part") && file.name !in activeNames) {
                runCatching { file.delete() }
            }
        }
    }

    /** Deletes the temp file of a failed or aborted upload after the transfer fails. */
    fun discardFailedFile(id: String) {
        val session = sessions.remove(id) ?: return
        runCatching { session.file.delete() }
        if (_playback.value?.id == id) {
            synchronized(sessionLock) { _playback.value = null }
        }
    }

    /** Reconciles live video sessions with their temp files. Returns the changed count. */
    @Synchronized
    fun reconcile(context: Context): Int {
        val now = System.currentTimeMillis()
        var changed = 0
        val iterator = sessions.entries.iterator()
        while (iterator.hasNext()) {
            val session = iterator.next().value
            val missing = !session.file.exists() ||
                (session.file.length() <= 0L && (session.complete || session.written > 0L))
            if (session.complete && missing) {
                synchronized(session.lock) {
                    session.complete = false
                    session.failed = true
                }
                changed++
            }
            if (session.failed || now - session.lastTouchedAt > SESSION_TTL_MS) {
                iterator.remove()
                runCatching { session.file.delete() }
                changed++
            }
        }
        if (changed > 0) {
            val openId = _playback.value?.id
            if (openId != null && sessions[openId] == null) {
                synchronized(sessionLock) { _playback.value = null }
            }
        }
        pruneSessions(now, context)
        return changed
    }

    fun cleanup(context: Context? = null) {
        pruneSessions(System.currentTimeMillis(), context)
    }

    fun isPlaybackOpen(id: String): Boolean = sessions.containsKey(id)

    private fun snapshot(session: Session): ActiveVideoPlayback {
        synchronized(session.lock) {
            return ActiveVideoPlayback(
                id = session.id,
                name = session.name,
                mimeType = session.mimeType,
                totalBytes = session.totalBytes,
                mode = session.mode,
                url = session.url,
                bytes = session.written,
                speedBps = session.speedBps,
                etaSeconds = session.etaSeconds,
                complete = session.complete,
                bufferingAhead = session.bufferingAhead,
                failed = session.failed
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
        val total = synchronized(session.lock) {
            if (session.totalBytes > 0L) session.totalBytes else session.file.length()
        }
        if (total <= 0L) {
            call.respondText("Not ready", status = HttpStatusCode.NotFound)
            return
        }
        session.lastTouchedAt = System.currentTimeMillis()
        // A failed upload cannot feed more bytes. Answer cleanly instead of sending a
        // short 206 body that looks like a corrupt file, so the player can retry.
        val failed = synchronized(session.lock) { session.failed }
        if (failed) {
            call.respondText(
                "The stream stopped. Retry the preview from the PC.",
                status = HttpStatusCode.ServiceUnavailable
            )
            return
        }
        val rangeHeader = call.request.header(HttpHeaders.Range)
        val range = ByteRange.parse(rangeHeader, total)
        if (range == null && !rangeHeader.isNullOrBlank()) {
            call.response.header(HttpHeaders.ContentRange, "bytes */$total")
            call.respondText(
                "That byte range is not in this file.",
                status = HttpStatusCode.RequestedRangeNotSatisfiable
            )
            return
        }
        val start = range?.first ?: 0L
        // A seek past the bytes of a finished-but-short stream is not satisfiable.
        val stateNow = synchronized(session.lock) {
            Triple(session.written, session.complete, session.file.length())
        }
        if (stateNow.second && start >= stateNow.first && start >= stateNow.third) {
            val available = minOf(stateNow.first, stateNow.third).coerceAtLeast(0L)
            call.response.header(HttpHeaders.ContentRange, "bytes */$available")
            call.respondText(
                "That byte range is not in this file.",
                status = HttpStatusCode.RequestedRangeNotSatisfiable
            )
            return
        }
        val end = range?.second ?: (total - 1L)
        val length = end - start + 1L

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
                    RandomAccessFile(session.file, "r").use { raf ->
                        var position = start
                        val buffer = ByteArray(64 * 1024)
                        var lastTouchAt = System.currentTimeMillis()
                        while (position <= end) {
                            val now = System.currentTimeMillis()
                            if (now - lastTouchAt >= 5_000L) {
                                lastTouchAt = now
                                session.lastTouchedAt = now
                            }
                            val state = synchronized(session.lock) {
                                Triple(session.written, session.complete, session.failed)
                            }
                            val written = state.first
                            val complete = state.second
                            val failed = state.third
                            if (failed) break
                            val availableEnd = minOf(written, end + 1L)
                            if (position < availableEnd) {
                                val want = minOf(buffer.size.toLong(), availableEnd - position).toInt()
                                raf.seek(position)
                                val read = raf.read(buffer, 0, want)
                                if (read <= 0) break
                                output.write(buffer, 0, read)
                                position += read
                                if (session.bufferingAhead) {
                                    synchronized(session.lock) { session.bufferingAhead = false }
                                    publish(session)
                                }
                            } else if (complete) {
                                break
                            } else {
                                if (!session.bufferingAhead) {
                                    synchronized(session.lock) { session.bufferingAhead = true }
                                    publish(session)
                                }
                                delay(80L)
                            }
                        }
                        output.flush()
                    }
                }
            }
        } catch (e: Exception) {
            Log.d(TAG, "Video stream ended: ${e.message}")
        } finally {
            // Stop showing "Buffering ahead..." when the request closes.
            if (session.bufferingAhead) {
                synchronized(session.lock) { session.bufferingAhead = false }
                publish(session)
            }
        }
    }

}
