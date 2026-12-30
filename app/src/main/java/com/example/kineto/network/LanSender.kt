package com.example.kineto.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.OpenableColumns
import android.util.Log
import com.example.kineto.prefs.AppPreferences
import com.example.kineto.repository.TransferQueueRepository
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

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
    private const val OFFER_ATTEMPTS = 180
    private const val OFFER_WINDOW_MS = 9_000L
    private const val OFFER_CONNECT_TIMEOUT_MS = 900
    private const val OFFER_READ_TIMEOUT_MS = 10_000
    private const val OFFER_RETRY_MAX_MS = 800L
    private const val ACCEPT_POLL_TIMEOUT_MS = 5_000
    private const val UPLOAD_RETRY_BACKOFF_MS = 1_500L
    private const val UPLOAD_TOTAL_TIMEOUT_MS = 30 * 60_000L
    private const val DONE_TIMEOUT_MS = 15_000
    private const val CANCEL_DONE_TIMEOUT_MS = 800
    private const val SIZE_HEADER = "X-Kineto-Expected-Size"

    private class Outgoing(val name: String, val size: Long, val uri: Uri)

    /** Per-send cancellation and live sockets, so concurrent sends cannot cancel each other. */
    private class SendControl {
        val cancelled = AtomicBoolean(false)
        val connections = ConcurrentHashMap.newKeySet<HttpURLConnection>()

        @Volatile
        var boundNetwork: Network? = null

        fun track(connection: HttpURLConnection): HttpURLConnection {
            if (cancelled.get()) {
                runCatching { connection.disconnect() }
            } else {
                connections.add(connection)
                if (cancelled.get() && connections.remove(connection)) {
                    runCatching { connection.disconnect() }
                }
            }
            return connection
        }

        fun release(connection: HttpURLConnection) {
            connections.remove(connection)
            runCatching { connection.disconnect() }
        }

        fun cancel() {
            cancelled.set(true)
            connections.forEach { connection ->
                runCatching { connection.disconnect() }
            }
            connections.clear()
        }
    }

    private data class HttpResult(val ok: Boolean, val code: Int, val body: String?)

    /** Active send threads keyed by their shared correlation/session ID. */
    private val activeSends = ConcurrentHashMap<String, SendControl>()

    fun isActive(): Boolean = activeSends.isNotEmpty()

    fun cancel() {
        activeSends.values.forEach { it.cancel() }
    }

    fun send(
        context: Context,
        peer: LanPeer,
        uris: List<Uri>,
        nonce: String? = null,
        sessionId: String? = null,
        onState: (String) -> Unit,
        onProgress: (Long, Long) -> Unit,
        onDone: (Boolean, String?) -> Unit,
        onFileResult: (Uri, Boolean, String?) -> Unit = { _, _, _ -> }
    ) {
        val appContext = context.applicationContext
        val correlationId = sessionId?.trim()?.takeIf { it.isNotEmpty() }
            ?: UUID.randomUUID().toString()
        val control = SendControl()
        activeSends.put(correlationId, control)?.cancel()
        Thread({
            var finished = false
            try {
                transfer(
                    appContext,
                    peer,
                    uris,
                    nonce,
                    correlationId,
                    control,
                    onState,
                    onProgress,
                    onFileResult
                ) { ok, note ->
                    if (!finished) {
                        finished = true
                        onDone(ok, note)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Wi-Fi send failed", e)
                if (!finished) onDone(false, e.message ?: "The Wi-Fi transfer failed.")
            } finally {
                activeSends.remove(correlationId, control)
                control.connections.clear()
            }
        }, "kineto-lan-send").start()
    }

    private fun transfer(
        context: Context,
        peer: LanPeer,
        uris: List<Uri>,
        nonce: String?,
        correlationId: String,
        control: SendControl,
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
        LanDiscovery.ensureInstanceId(context)
        control.boundNetwork = findLanNetwork(context)
        val body = JSONObject()
            .put("deviceName", localName(context))
            .put("fileCount", files.size)
            .put("totalBytes", total)
            // Persistent id of this phone for the trust list.
            .put("instanceId", LanDiscovery.instanceId)
            // One-time nonce from the receiver's NFC/QR handshake, when present.
            .put("nonce", nonce.orEmpty())
            // Shared by sender, receiver, HUD and notifications for this transfer.
            .put("sessionId", correlationId)
            .put("correlationId", correlationId)
            .toString()

        val offered = offer(control, "$base/api/peer/offer", body)
        val id = offered.id
        if (id == null) {
            val note = when {
                control.cancelled.get() -> "Transfer cancelled."
                !offered.error.isNullOrBlank() -> offered.error
                else -> "Could not reach ${peer.name} at ${peer.host}:${peer.port}. Check both phones are on the same Wi-Fi."
            }
            onDone(false, note)
            return
        }
        onState("waiting")
        if (!waitForAccept(control, "$base/api/peer/offer/$id")) {
            onDone(
                false,
                if (control.cancelled.get()) "Transfer cancelled."
                else "The other phone did not accept."
            )
            return
        }
        onState("accepted")

        var sentBefore = 0L
        var sentCount = 0
        var failedCount = 0
        var firstFailure: String? = null
        for (file in files) {
            if (control.cancelled.get()) {
                onDone(false, "Transfer cancelled.")
                return
            }
            waitWhilePaused(control)
            if (control.cancelled.get()) {
                onDone(false, "Transfer cancelled.")
                return
            }
            val uploadUrl = "$base/api/peer/file/$id?name=${URLEncoder.encode(file.name, "UTF-8")}"
            var ok = false
            var attempt = 0
            var lastFailure: String? = null
            while (attempt < 2 && !ok && !control.cancelled.get()) {
                attempt++
                try {
                    // The receiver keeps a partial file keyed by sender, name and size.
                    // Ask for its byte offset so a retry, or a new Retry tap, appends.
                    val resumeOffset = fetchResumeOffset(
                        control, base, id, file.name, file.size
                    )
                    ok = upload(
                        url = uploadUrl,
                        context = context,
                        file = file,
                        sentBefore = sentBefore,
                        total = total,
                        control = control,
                        onProgress = onProgress,
                        offset = resumeOffset
                    )
                } catch (e: IOException) {
                    if (control.cancelled.get()) break
                    val reason = describeUploadFailure(e, peer)
                    lastFailure = reason
                    Log.w(TAG, "Upload of ${file.name} failed (try $attempt/2): $reason")
                    if (attempt < 2) {
                        // Re-check the network and the accepted offer before a second try;
                        // do not hammer a dead or restarting socket.
                        control.boundNetwork = findLanNetwork(context)
                        if (!sleepUnlessCancelled(control, UPLOAD_RETRY_BACKOFF_MS)) break
                        if (control.cancelled.get()) break
                        if (!offerAccepted(control, "$base/api/peer/offer/$id")) {
                            lastFailure = "The receiver closed or restarted the transfer. Start the send again."
                            break
                        }
                    }
                } catch (e: Exception) {
                    if (control.cancelled.get()) break
                    val reason = e.message?.takeIf { it.isNotBlank() }
                        ?: "The connection to ${peer.host}:${peer.port} failed."
                    lastFailure = reason
                    Log.w(TAG, "Upload of ${file.name} failed (try $attempt/2): $reason")
                    break
                }
            }
            if (ok) {
                sentCount++
                sentBefore += file.size
                onProgress(sentBefore, total)
                onFileResult(file.uri, true, null)
            } else {
                if (control.cancelled.get()) {
                    onDone(false, "Transfer cancelled.")
                    return
                }
                failedCount++
                val reason = lastFailure ?:
                    "The connection to ${peer.host}:${peer.port} failed."
                val note = "Could not send ${file.name}: $reason"
                if (firstFailure == null) firstFailure = note
                Log.w(TAG, "File failed, continuing batch: ${file.name} ($reason)")
                onFileResult(file.uri, false, note)
                // Advance the progress base only when the receiver will not have bytes
                // for this file, so the session total stays honest.
                onProgress(sentBefore, total)
            }
        }

        val allSent = failedCount == 0 && sentCount == files.size
        val doneBody = JSONObject()
            .put("sessionId", correlationId)
            .put("fileCount", files.size)
            .put("totalBytes", total)
            .put("sentCount", sentCount)
            .put("sentBytes", sentBefore)
            .toString()
        val done = post(control, "$base/api/peer/done/$id", doneBody, DONE_TIMEOUT_MS)
        val verified = done.ok && allSent && isVerifiedDone(done)
        val failureNote = when {
            control.cancelled.get() -> "Transfer cancelled."
            !allSent && failedCount > 0 && sentCount > 0 ->
                "$failedCount of ${files.size} files failed."
            !allSent && failedCount > 0 -> firstFailure ?: "The Wi-Fi transfer failed."
            !done.ok -> {
                val remote = parseError(done.body)
                remote?.let { "The other phone did not confirm the transfer: $it" }
                    ?: "The other phone did not confirm the transfer."
            }
            !verified -> {
                val remote = parseError(done.body)
                remote ?: "The other phone could not verify the transfer."
            }
            else -> null
        }
        onDone(verified, failureNote)
    }

    /** Reads the receiver's verification result, keeping older servers compatible. */
    private fun isVerifiedDone(result: HttpResult): Boolean {
        if (!result.ok) return false
        val text = result.body?.trim().orEmpty()
        if (text.isEmpty()) return true
        return try {
            val json = JSONObject(text)
            if (json.has("ok") && !json.optBoolean("ok", true)) return false
            if (json.has("verified") && !json.optBoolean("verified", false)) return false
            if (json.has("complete") && !json.optBoolean("complete", false)) return false
            true
        } catch (_: Exception) {
            // Some older receivers returned a plain 200 without JSON.
            true
        }
    }

    private fun parseError(body: String?): String? {
        val text = body?.trim().orEmpty()
        if (text.isEmpty()) return null
        return runCatching {
            JSONObject(text).optString("error").trim().takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    /** Holds the thread while the queue is paused; Resume wakes it within ~100 ms. */
    private fun waitWhilePaused(control: SendControl) {
        while (!control.cancelled.get() && TransferQueueRepository.isPaused()) {
            try {
                Thread.sleep(100L)
            } catch (_: InterruptedException) {
                return
            }
        }
    }

    private class OfferAttempt(
        val id: String?,
        val retry: Boolean,
        val error: String? = null
    )

    /** A quick network switch can drop one try, so the offer is retried until the window ends. */
    private fun offer(control: SendControl, url: String, body: String): OfferAttempt {
        var attempt = 0
        var lastError: String? = null
        var backoffMs = 100L
        val deadline = SystemClock.elapsedRealtime() + OFFER_WINDOW_MS
        while (attempt < OFFER_ATTEMPTS) {
            if (control.cancelled.get()) return OfferAttempt(null, retry = false, error = lastError)
            attempt++
            val result = offerOnce(control, url, body)
            if (result.id != null) return result
            if (result.error != null) lastError = result.error
            if (!result.retry) return result
            if (attempt >= OFFER_ATTEMPTS) break
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0L) break
            val wait = minOf(backoffMs, OFFER_RETRY_MAX_MS, remaining)
            backoffMs = (backoffMs * 2L).coerceAtMost(OFFER_RETRY_MAX_MS)
            if (!sleepUnlessCancelled(control, wait)) {
                return OfferAttempt(null, retry = false, error = lastError)
            }
        }
        return OfferAttempt(null, retry = false, error = lastError)
    }

    /** Sleeps in short steps so Cancel and short backoff are both responsive. */
    private fun sleepUnlessCancelled(control: SendControl, ms: Long): Boolean {
        val deadline = SystemClock.elapsedRealtime() + ms
        while (!control.cancelled.get() && SystemClock.elapsedRealtime() < deadline) {
            val remain = (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1L)
            try {
                Thread.sleep(minOf(100L, remain))
            } catch (_: InterruptedException) {
                return false
            }
        }
        return !control.cancelled.get()
    }

    /** Checks that the receiver still knows this offer as accepted. */
    private fun offerAccepted(control: SendControl, url: String): Boolean {
        val connection = open(control, url, "GET", OFFER_CONNECT_TIMEOUT_MS, 3_000) ?: return false
        return try {
            val code = connection.responseCode
            if (code !in 200..299) return false
            val state = JSONObject(
                connection.inputStream.bufferedReader().use { it.readText() }
            ).optString("state")
            state == "accepted"
        } catch (_: Exception) {
            false
        } finally {
            control.release(connection)
        }
    }

    /** Checks the receiver still has this transfer accepted before a retry. */
    private fun describeUploadFailure(e: IOException, peer: LanPeer): String {
        val target = "${peer.host}:${peer.port}"
        val text = e.message.orEmpty()
        return when {
            text.equals("cancelled", ignoreCase = true) -> "Transfer cancelled."
            e is java.net.ConnectException ->
                "Could not connect to $target. Check both phones are on the same Wi-Fi and receiving is on."
            e is java.net.SocketTimeoutException ->
                "The phone at $target did not answer. Check the Wi-Fi link and try again."
            e is java.net.SocketException && (
                text.contains("Broken pipe", ignoreCase = true) ||
                    text.contains("Connection reset", ignoreCase = true) ||
                    text.contains("aborted", ignoreCase = true)
                ) ->
                "The connection to $target broke during the upload. Check Wi-Fi and try again."
            text.isNotBlank() -> text
            else -> "The connection to $target failed."
        }
    }

    private fun offerOnce(control: SendControl, url: String, body: String): OfferAttempt {
        val connection = open(
            control,
            url,
            "POST",
            OFFER_CONNECT_TIMEOUT_MS,
            OFFER_READ_TIMEOUT_MS
        ) ?: return OfferAttempt(null, retry = !control.cancelled.get())
        return try {
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(body.toByteArray()) }
            val code = connection.responseCode
            if (code !in 200..299) {
                val errorText = runCatching {
                    connection.errorStream?.bufferedReader()?.use { it.readText() }
                }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }?.take(200)
                // 409 means the receiver is still arming; 5xx is a transient start failure.
                val retry = code == 409 || code in 500..599
                Log.w(TAG, "Offer failed with HTTP $code: ${errorText ?: ""}")
                OfferAttempt(null, retry = retry, error = errorText)
            } else {
                val text = connection.inputStream.bufferedReader().use { it.readText() }
                val id = JSONObject(text).optString("id").takeIf { it.isNotBlank() }
                if (id == null) {
                    OfferAttempt(null, retry = true, error = "The other phone sent no offer id.")
                } else {
                    OfferAttempt(id, retry = false)
                }
            }
        } catch (e: Exception) {
            val target = runCatching { URL(url) }.getOrNull()?.let {
                "${it.host}:${if (it.port > 0) it.port else 80}"
            } ?: url
            val reason = if (e is java.net.ConnectException) {
                "Could not connect to $target."
            } else {
                e.message?.takeIf { it.isNotBlank() } ?: "Connection to $target failed."
            }
            Log.w(TAG, "Offer failed: $reason")
            OfferAttempt(null, retry = !control.cancelled.get(), error = reason)
        } finally {
            // Never reuse this socket after a long waitForAccept() poll.
            control.release(connection)
        }
    }

    private fun waitForAccept(control: SendControl, url: String): Boolean {
        val deadline = System.currentTimeMillis() + ACCEPT_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            if (control.cancelled.get()) return false
            val connection = open(control, url, "GET", readTimeoutMs = ACCEPT_POLL_TIMEOUT_MS)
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
            } finally {
                control.release(connection)
            }
            try {
                Thread.sleep(40L)
            } catch (_: InterruptedException) {
                return false
            }
        }
        return false
    }

    /** Reads the receiver's partial-file length so a retry can append. */
    private fun fetchResumeOffset(
        control: SendControl,
        base: String,
        offerId: String,
        name: String,
        size: Long
    ): Long {
        if (size <= 0L) return 0L
        val url = "$base/api/peer/offset/${URLEncoder.encode(offerId, "UTF-8")}" +
            "?name=${URLEncoder.encode(name, "UTF-8")}&expected=$size"
        val connection = open(control, url, "GET", OFFER_CONNECT_TIMEOUT_MS, 5_000) ?: return 0L
        return try {
            val code = connection.responseCode
            if (code !in 200..299) return 0L
            val text = connection.inputStream.bufferedReader().use { it.readText() }
            JSONObject(text).optLong("offset", 0L).coerceIn(0L, size)
        } catch (_: Exception) {
            0L
        } finally {
            control.release(connection)
        }
    }

    private fun upload(
        url: String,
        context: Context,
        file: Outgoing,
        sentBefore: Long,
        total: Long,
        control: SendControl,
        onProgress: (Long, Long) -> Unit,
        offset: Long = 0L
    ): Boolean {
        if (control.cancelled.get()) throw IOException("cancelled")
        val connection = open(control, url, "POST")
            ?: throw IOException(
                if (control.cancelled.get()) "cancelled"
                else "Could not open a connection to the receiver."
            )
        return try {
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/octet-stream")
            // Stream in chunks so a wrong provider size cannot abort the upload, but
            // still send the known size so the receiver can verify the final byte count.
            if (file.size > 0L) {
                connection.setRequestProperty(SIZE_HEADER, file.size.toString())
            }
            val start = if (file.size > 0L) offset.coerceIn(0L, file.size) else 0L
            connection.setRequestProperty("X-Kineto-Offset", start.toString())
            connection.setChunkedStreamingMode(BUFFER)
            val input = context.contentResolver.openInputStream(file.uri)
            if (input == null) {
                Log.w(TAG, "Could not open ${file.name} for reading")
                throw IOException("Could not read ${file.name} on this phone.")
            }
            val deadline = SystemClock.elapsedRealtime() + UPLOAD_TOTAL_TIMEOUT_MS
            var written = 0L
            connection.outputStream.use { output ->
                input.use { stream ->
                    val buffer = ByteArray(BUFFER)
                    var skipped = 0L
                    while (skipped < start) {
                        if (control.cancelled.get()) throw IOException("cancelled")
                        val want = minOf(buffer.size.toLong(), start - skipped).toInt()
                        val read = stream.read(buffer, 0, want)
                        if (read < 0) {
                            throw IOException("The source file changed before it could resume.")
                        }
                        skipped += read
                    }
                    var here = 0L
                    var lastReport = 0L
                    while (true) {
                        waitWhilePaused(control)
                        if (control.cancelled.get()) throw IOException("cancelled")
                        if (SystemClock.elapsedRealtime() > deadline) {
                            throw IOException("The upload to the other phone timed out.")
                        }
                        val read = stream.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        output.write(buffer, 0, read)
                        here += read
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastReport >= PROGRESS_INTERVAL_MS) {
                            lastReport = now
                            onProgress(sentBefore + start + here, total)
                        }
                    }
                    written = here
                }
            }
            if (file.size > 0L && start + written != file.size) {
                throw IOException("Read ${start + written} of ${file.size} bytes from ${file.name}")
            }
            if (control.cancelled.get()) throw IOException("cancelled")
            val code = connection.responseCode
            val bodyText = if (code in 200..299) {
                runCatching { connection.inputStream.use { it.readBytes() } }
                ""
            } else {
                runCatching {
                    connection.errorStream?.bufferedReader()?.use { it.readText() }
                }.getOrNull()?.trim()?.take(200).orEmpty()
            }
            if (code !in 200..299) {
                throw IOException(bodyText.ifBlank { "Receiver answered HTTP $code." })
            }
            true
        } catch (e: IOException) {
            if (!control.cancelled.get()) {
                Log.w(TAG, "Upload of ${file.name} failed: ${e.message}")
            }
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Upload of ${file.name} failed: ${e.message}")
            throw IOException(e.message ?: "Upload failed.")
        } finally {
            control.release(connection)
        }
    }

    private fun post(
        control: SendControl,
        url: String,
        body: String,
        readTimeoutMs: Int = DONE_TIMEOUT_MS
    ): HttpResult {
        if (control.cancelled.get()) return HttpResult(false, 0, null)
        val connection = open(control, url, "POST", readTimeoutMs = readTimeoutMs)
            ?: return HttpResult(false, 0, null)
        return try {
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(body.toByteArray()) }
            val code = connection.responseCode
            val text = if (code in 200..299) {
                runCatching {
                    connection.inputStream.bufferedReader().use { it.readText() }
                }.getOrNull()
            } else {
                runCatching {
                    connection.errorStream?.bufferedReader()?.use { it.readText() }
                }.getOrNull()
            }
            HttpResult(code in 200..299, code, text)
        } catch (e: Exception) {
            Log.w(TAG, "POST $url failed: ${e.message}")
            HttpResult(false, 0, null)
        } finally {
            control.release(connection)
        }
    }

    private fun open(
        control: SendControl,
        url: String,
        method: String,
        connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = READ_TIMEOUT_MS
    ): HttpURLConnection? {
        return try {
            if (control.cancelled.get()) return null
            val target = URL(url)
            if (!CleartextPolicy.allows(target)) {
                Log.w(TAG, "Blocked cleartext HTTP to a public host")
                return null
            }
            val raw = control.boundNetwork?.openConnection(target) ?: target.openConnection()
            (raw as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                useCaches = false
                // Do not keep a socket alive across a long waitForAccept() or file stream.
                setRequestProperty("Connection", "close")
            }.also { control.track(it) }
        } catch (e: Exception) {
            Log.w(TAG, "Bad address $url: ${e.message}")
            null
        }
    }

    /** Active Wi-Fi network, so sockets do not leave over cellular or a VPN. */
    private fun findLanNetwork(context: Context): Network? {
        return try {
            val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE)
                as? ConnectivityManager ?: return null
            fun isLan(network: Network): Boolean {
                val caps = manager.getNetworkCapabilities(network) ?: return false
                return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            }
            val active = manager.activeNetwork
            if (active != null && isLan(active)) return active
            // No deprecated allNetworks scan: fall back to null and let the socket use
            // the system default route when the active network is not Wi-Fi/Ethernet.
            null
        } catch (e: Exception) {
            null
        }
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
