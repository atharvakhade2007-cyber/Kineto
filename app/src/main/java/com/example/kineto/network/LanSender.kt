package com.example.kineto.network

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.OpenableColumns
import android.util.Log
import com.example.kineto.prefs.AppPreferences
import com.example.kineto.repository.TransferQueueRepository
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Sends files straight to another phone's server over the local network.
 *
 * This is the LocalSend shape: ask first, wait for an answer, then stream the bytes. It
 * runs on Wi-Fi and needs no Bluetooth and no Google Play services.
 *
 * Each file is sent on its own so one bad file fails only itself: the caller hears about
 * every file through [onFileResult], and the rest of the batch keeps going. The queue
 * pause flag is checked between chunks, so Pause and Resume work without dropping the
 * connection or restarting finished files.
 */
object LanSender {

    private const val TAG = "LanSender"
    private const val BUFFER = 1024 * 1024
    private const val CONNECT_TIMEOUT_MS = 6_000
    private const val READ_TIMEOUT_MS = 60_000
    private const val ACCEPT_TIMEOUT_MS = 90_000L

    /** How often the send animation may be updated while bytes flow. */
    private const val PROGRESS_INTERVAL_MS = 100L

    /** The receiver may still be binding its server right after the NFC tap. */
    private const val OFFER_ATTEMPTS = 30
    private const val OFFER_RETRY_MS = 50L
    private const val OFFER_WINDOW_MS = 2_500L
    private const val OFFER_CONNECT_TIMEOUT_MS = 900

    private class Outgoing(val name: String, val size: Long, val uri: Uri)

    /** Set by the Cancel button; every loop below checks it and stops early. */
    @Volatile
    private var cancelled = false

    fun cancel() {
        cancelled = true
    }

    private fun resetCancel() {
        cancelled = false
    }

    fun send(
        context: Context,
        peer: LanPeer,
        uris: List<Uri>,
        onState: (String) -> Unit,
        onProgress: (Long, Long) -> Unit,
        onDone: (Boolean, String?) -> Unit,
        onFileResult: (Uri, Boolean, String?) -> Unit = { _, _, _ -> }
    ) {
        val appContext = context.applicationContext
        resetCancel()
        Thread({
            var finished = false
            try {
                transfer(appContext, peer, uris, onState, onProgress, onFileResult) { ok, note ->
                    if (!finished) {
                        finished = true
                        onDone(ok, note)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Wi-Fi send failed", e)
                if (!finished) onDone(false, e.message ?: "The Wi-Fi transfer failed.")
            }
        }, "kineto-lan-send").start()
    }

    private fun transfer(
        context: Context,
        peer: LanPeer,
        uris: List<Uri>,
        onState: (String) -> Unit,
        onProgress: (Long, Long) -> Unit,
        onFileResult: (Uri, Boolean, String?) -> Unit,
        onDone: (Boolean, String?) -> Unit
    ) {
        val files = uris.mapNotNull { uri ->
            val name = nameOf(context, uri)
            val size = sizeOf(context, uri)
            Outgoing(name, size, uri)
        }
        if (files.isEmpty()) {
            onDone(false, "Could not read the selected files.")
            return
        }

        val total = files.sumOf { it.size }
        val base = "http://${peer.host}:${peer.port}"
        val body = JSONObject()
            .put("deviceName", localName(context))
            .put("fileCount", files.size)
            .put("totalBytes", total)
            // Persistent id so the receiver can skip its one-tap prompt once trusted.
            .put("instanceId", LanDiscovery.instanceId)
            .toString()

        val id = offer("$base/api/peer/offer", body)
        if (id == null) {
            onDone(false, "Could not reach ${peer.name} over Wi-Fi.")
            return
        }
        onState("waiting")
        if (!waitForAccept("$base/api/peer/offer/$id")) {
            onDone(false, if (cancelled) "Transfer cancelled." else "The other phone did not accept.")
            return
        }
        onState("accepted")

        var sentBefore = 0L
        var sentCount = 0
        var failedCount = 0
        var firstFailure: String? = null
        for (file in files) {
            if (cancelled) {
                onDone(false, "Transfer cancelled.")
                return
            }
            waitWhilePaused()
            if (cancelled) {
                onDone(false, "Transfer cancelled.")
                return
            }
            val ok = try {
                upload(
                    url = "$base/api/peer/file/$id?name=${URLEncoder.encode(file.name, "UTF-8")}",
                    context = context,
                    file = file,
                    sentBefore = sentBefore,
                    total = total,
                    onProgress = onProgress
                )
            } catch (e: Exception) {
                Log.w(TAG, "Upload of ${file.name} failed", e)
                false
            }
            if (ok) {
                sentCount++
                sentBefore += file.size
                onProgress(sentBefore, total)
                onFileResult(file.uri, true, null)
            } else {
                if (cancelled) {
                    onDone(false, "Transfer cancelled.")
                    return
                }
                failedCount++
                val note = "Could not send ${file.name}."
                if (firstFailure == null) firstFailure = note
                Log.w(TAG, "File failed, continuing batch: ${file.name}")
                onFileResult(file.uri, false, note)
                // Advance the progress base only when the receiver will not have bytes
                // for this file, so the session total stays honest.
                onProgress(sentBefore, total)
            }
        }
        post("$base/api/peer/done/$id", "{}")
        val note = when {
            failedCount > 0 && sentCount > 0 -> "$failedCount of ${files.size} files failed."
            failedCount > 0 -> firstFailure ?: "The Wi-Fi transfer failed."
            else -> null
        }
        // One good file means the session can end as done; failed files keep their own
        // FAILED state and Retry action in the queue.
        onDone(sentCount > 0, note)
    }

    /** Holds the thread while the queue is paused; Resume wakes it within ~100 ms. */
    private fun waitWhilePaused() {
        while (!cancelled && TransferQueueRepository.isPaused()) {
            try {
                Thread.sleep(100L)
            } catch (_: InterruptedException) {
                return
            }
        }
    }

    private class OfferAttempt(val id: String?, val retry: Boolean)

    /** A quick network switch can drop one try, so the offer is tried a few times. */
    private fun offer(url: String, body: String): String? {
        var attempt = 0
        val deadline = SystemClock.elapsedRealtime() + OFFER_WINDOW_MS
        while (attempt < OFFER_ATTEMPTS) {
            if (cancelled) return null
            attempt++
            val result = offerOnce(url, body)
            if (result.id != null) return result.id
            if (!result.retry) return null
            if (attempt >= OFFER_ATTEMPTS) break
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0L) break
            try {
                Thread.sleep(minOf(OFFER_RETRY_MS, remaining))
            } catch (_: InterruptedException) {
                return null
            }
        }
        return null
    }

    private fun offerOnce(url: String, body: String): OfferAttempt {
        val connection = open(url, "POST", OFFER_CONNECT_TIMEOUT_MS)
            ?: return OfferAttempt(null, retry = true)
        var ok = false
        return try {
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(body.toByteArray()) }
            val code = connection.responseCode
            if (code !in 200..299) {
                runCatching { connection.errorStream?.use { it.readBytes() } }
                OfferAttempt(null, retry = false)
            } else {
                val text = connection.inputStream.bufferedReader().use { it.readText() }
                val id = JSONObject(text).optString("id").takeIf { it.isNotBlank() }
                ok = id != null
                OfferAttempt(id, retry = false)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Offer failed: ${e.message}")
            OfferAttempt(null, retry = true)
        } finally {
            // A clean request stays in the keep-alive pool, so the next file reuses the
            // same socket instead of opening a new one.
            if (!ok) connection.disconnect()
        }
    }

    private fun waitForAccept(url: String): Boolean {
        val deadline = System.currentTimeMillis() + ACCEPT_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            if (cancelled) return false
            val connection = open(url, "GET")
            if (connection == null) {
                try {
                    Thread.sleep(300L)
                } catch (_: InterruptedException) {
                    return false
                }
                continue
            }
            try {
                val code = connection.responseCode
                if (code == 404 || code == 410) return false
                if (code in 200..299) {
                    val state = JSONObject(
                        connection.inputStream.bufferedReader().use { it.readText() }
                    ).optString("state")
                    when (state) {
                        "accepted" -> return true
                        "rejected" -> return false
                    }
                }
            } catch (e: Exception) {
                // A network switch can drop one poll. Keep trying until the deadline.
                Log.d(TAG, "Accept poll retry: ${e.message}")
            } finally {
                connection.disconnect()
            }
            try {
                Thread.sleep(40L)
            } catch (_: InterruptedException) {
                return false
            }
        }
        return false
    }

    private fun upload(
        url: String,
        context: Context,
        file: Outgoing,
        sentBefore: Long,
        total: Long,
        onProgress: (Long, Long) -> Unit
    ): Boolean {
        val connection = open(url, "POST") ?: return false
        var ok = false
        return try {
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/octet-stream")
            // A known length lets the receiver size its progress and decide about the
            // duplicate check before the first byte lands.
            if (file.size > 0L) {
                connection.setFixedLengthStreamingMode(file.size)
            } else {
                connection.setChunkedStreamingMode(BUFFER)
            }
            val input = context.contentResolver.openInputStream(file.uri)
            if (input == null) {
                Log.w(TAG, "Could not open ${file.name} for reading")
                connection.disconnect()
                return false
            }
            connection.outputStream.use { output ->
                input.use { stream ->
                    val buffer = ByteArray(BUFFER)
                    var here = 0L
                    var lastReport = 0L
                    while (true) {
                        waitWhilePaused()
                        if (cancelled) throw java.io.IOException("cancelled")
                        val read = stream.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        output.write(buffer, 0, read)
                        here += read
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastReport >= PROGRESS_INTERVAL_MS) {
                            lastReport = now
                            onProgress(sentBefore + here, total)
                        }
                    }
                }
            }
            val code = connection.responseCode
            // Read the small JSON reply so the socket returns to the pool.
            runCatching { connection.inputStream.use { it.readBytes() } }
            ok = code in 200..299
            ok
        } catch (e: Exception) {
            Log.w(TAG, "Upload of ${file.name} failed", e)
            false
        } finally {
            if (!ok) connection.disconnect()
        }
    }

    private fun post(url: String, body: String): Boolean {
        val connection = open(url, "POST") ?: return false
        var ok = false
        return try {
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(body.toByteArray()) }
            val code = connection.responseCode
            runCatching { connection.inputStream.use { it.readBytes() } }
            ok = code in 200..299
            ok
        } catch (e: Exception) {
            false
        } finally {
            if (!ok) connection.disconnect()
        }
    }

    private fun open(
        url: String,
        method: String,
        connectTimeoutMs: Int = CONNECT_TIMEOUT_MS
    ): HttpURLConnection? = try {
        (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = connectTimeoutMs
            readTimeout = READ_TIMEOUT_MS
            useCaches = false
        }
    } catch (e: Exception) {
        Log.w(TAG, "Bad address $url", e)
        null
    }

    private fun localName(context: Context): String {
        AppPreferences.ensureLoaded(context)
        val chosen = AppPreferences.displayName.value
        return chosen.ifBlank { Build.MODEL?.trim().orEmpty().ifBlank { "Android phone" } }
    }

    private fun nameOf(context: Context, uri: Uri): String {
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "file"
        runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) {
                    cursor.getString(0)?.let { name = it }
                }
            }
        }
        return name
    }

    private fun sizeOf(context: Context, uri: Uri): Long {
        var size = 0L
        runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) size = cursor.getLong(0)
            }
        }
        return size
    }
}
