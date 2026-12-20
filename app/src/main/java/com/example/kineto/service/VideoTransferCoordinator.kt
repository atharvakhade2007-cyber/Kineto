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
import io.ktor.utils.io.write
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
    val bufferingAhead: Boolean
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
        var lastSampleAt: Long = startedAt
        var lastSampleBytes: Long = 0L
        var lastPublishAt: Long = 0L
        var lastTouchedAt: Long = startedAt
        var bytesAtComplete: Long = -1L
    }

    private val _prompt = MutableStateFlow<VideoPrompt?>(null)
    val prompt: StateFlow<VideoPrompt?> = _prompt.asStateFlow()

    private val _playback = MutableStateFlow<ActiveVideoPlayback?>(null)
    val playback: StateFlow<ActiveVideoPlayback?> = _playback.asStateFlow()

    private val promptLock = Any()
    private val promptQueue = ArrayDeque<VideoPrompt>()
    private val promptIds = ConcurrentHashMap.newKeySet<String>()
    private val decisions = ConcurrentHashMap<String, String>()
    private val decisionAt = ConcurrentHashMap<String, Long>()

    private val sessions = ConcurrentHashMap<String, Session>()
    private val sessionLock = Any()

    @Volatile
    private var server: Any? = null

    @Volatile
    private var serverPort: Int = 0

    // ------------------------------------------------------------ prompt flow

    fun ask(name: String, sizeBytes: Long, mimeType: String): String {
        prunePrompts()
        val id = UUID.randomUUID().toString()
        val item = VideoPrompt(
            id = id,
            name = name,
            sizeBytes = sizeBytes.coerceAtLeast(0L),
            mimeType = mimeType
        )
        synchronized(promptLock) {
            promptQueue.addLast(item)
            promptIds.add(id)
            _prompt.value = promptQueue.firstOrNull()
        }
        return id
    }

    /** Returns "pending", "download", "stream", "decline", or null for an unknown id. */
    fun stateOf(id: String): String? {
        val decision = decisions[id]
        if (decision != null) return decision
        return if (id in promptIds) "pending" else null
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

    private fun prunePrompts() {
        val now = System.currentTimeMillis()
        promptIds.filter { id ->
            val at = decisionAt[id]
            if (at != null && now - at > 5 * 60_000L) {
                decisions.remove(id)
                decisionAt.remove(id)
                promptIds.remove(id)
                true
            } else {
                false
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
            val id = UUID.randomUUID().toString()
            val dir = File(context.applicationContext.cacheDir, "video_streams").apply { mkdirs() }
            val file = File(dir, "$id.part")
            val url = "http://127.0.0.1:$serverPort/stream/$id"
            val session = Session(id, name, mimeType, totalBytes, file, mode, url)
            session.lastSampleAt = System.currentTimeMillis()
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
            val dt = now - session.lastSampleAt
            if (dt >= PUBLISH_INTERVAL_MS) {
                val delta = written - session.lastSampleBytes
                if (dt > 0 && delta > 0) {
                    val instant = delta * 1000L / dt
                    session.speedBps = if (session.speedBps <= 0L) {
                        instant
                    } else {
                        (session.speedBps * 2L + instant) / 3L
                    }
                }
                session.lastSampleAt = now
                session.lastSampleBytes = written
                if (session.totalBytes > 0L && session.speedBps > 0L) {
                    session.etaSeconds = ((session.totalBytes - written)
                        .coerceAtLeast(0L) * 1000L) / session.speedBps
                }
            }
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
            if (success) {
                session.speedBps = 0L
                session.etaSeconds = 0L
                session.bufferingAhead = false
            }
        }
        publish(session)
    }

    fun dismissPlayback(id: String?) {
        val target = id ?: _playback.value?.id ?: return
        val session = sessions.remove(target) ?: return
        synchronized(session.lock) {
            runCatching { session.file.delete() }
        }
        if (_playback.value?.id == target) {
            synchronized(sessionLock) {
                val next = sessions.values
                    .filter { it.complete }
                    .maxByOrNull { it.lastTouchedAt }
                _playback.value = next?.let { snapshot(it) }
            }
        }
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
                bufferingAhead = session.bufferingAhead
            )
        }
    }

    private fun publish(session: Session) {
        val value = snapshot(session)
        if (_playback.value?.id == session.id || _playback.value == null) {
            _playback.value = value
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
        val rangeHeader = call.request.header(HttpHeaders.Range)
        val range = parseRange(rangeHeader, total)
        if (range == null && !rangeHeader.isNullOrBlank()) {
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
                RandomAccessFile(session.file, "r").use { raf ->
                    var position = start
                    val buffer = ByteArray(64 * 1024)
                    while (position <= end) {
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
                            write(buffer, 0, read)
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
                    flush()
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

    private fun parseRange(header: String?, totalSize: Long): Pair<Long, Long>? {
        if (header.isNullOrBlank()) return null
        val value = header.trim()
        if (!value.startsWith("bytes=", ignoreCase = true)) return null
        val spec = value.substring(6).substringBefore(',').trim()
        val dash = spec.indexOf('-')
        if (dash < 0) return null
        val startText = spec.substring(0, dash).trim()
        val endText = spec.substring(dash + 1).trim()
        if (startText.isEmpty()) {
            val suffix = endText.toLongOrNull() ?: return null
            if (suffix <= 0L) return null
            return (totalSize - suffix).coerceAtLeast(0L) to (totalSize - 1L)
        }
        val start = startText.toLongOrNull() ?: return null
        if (start < 0L || start >= totalSize) return null
        val end = if (endText.isEmpty()) totalSize - 1L
        else endText.toLongOrNull() ?: return null
        if (end < start) return null
        return start to end.coerceAtMost(totalSize - 1L)
    }
}
