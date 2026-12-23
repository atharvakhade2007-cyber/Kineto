package com.example.kineto.service

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

internal data class RelayRequestHead(
    val text: String,
    val method: String,
    val contentLength: Long,
    val chunked: Boolean
)

/**
 * Rewrites one HTTP request head. Any client-supplied forwarding headers are dropped
 * and replaced with the values owned by the local TLS relay.
 */
internal fun rewriteRelayRequestHead(raw: String, clientIp: String): RelayRequestHead? {
    val lines = raw.split("\r\n")
    val firstLine = lines.firstOrNull().orEmpty()
    if (!looksLikeHttpRequestText(firstLine)) return null
    val method = firstLine.substringBefore(' ').uppercase()
    var contentLength = -1L
    var chunked = false
    val kept = ArrayList<String>(lines.size + 2)
    kept.add(firstLine)
    for (index in 1 until lines.size) {
        val line = lines[index]
        if (line.isEmpty()) continue
        val lower = line.lowercase()
        when {
            lower.startsWith("content-length:") -> {
                contentLength = line.substringAfter(':').trim().toLongOrNull() ?: -1L
                kept.add(line)
            }
            lower.startsWith("transfer-encoding:") && lower.contains("chunked") -> {
                chunked = true
                kept.add(line)
            }
            // Never trust forwarding headers supplied by the remote client.
            lower.startsWith("x-forwarded-proto:") -> Unit
            lower.startsWith("x-forwarded-for:") -> Unit
            else -> kept.add(line)
        }
    }
    kept.add("X-Forwarded-Proto: https")
    if (clientIp.isNotEmpty()) {
        kept.add("X-Forwarded-For: $clientIp")
    }
    return RelayRequestHead(
        text = kept.joinToString("\r\n", postfix = "\r\n\r\n"),
        method = method,
        contentLength = contentLength,
        chunked = chunked
    )
}

private fun looksLikeHttpRequestText(first: String): Boolean {
    val parts = first.split(' ')
    if (parts.size < 3) return false
    val method = parts[0]
    return method.isNotEmpty() && method.all { it.isUpperCase() } &&
        parts[2].startsWith("HTTP/")
}

/**
 * Ends TLS on [listenPort] and copies every byte to the plain HTTP server on
 * [targetPort] at 127.0.0.1.
 *
 * Ktor 2.3.6 CIO cannot serve HTTPS itself, so this small relay gives the PC a real
 * HTTPS link without changing the server code. The extra copy stays on the phone, so
 * the Wi-Fi speed does not change.
 */
class TlsRelay(
    private val sslContext: SSLContext,
    private val listenPort: Int,
    private val targetPort: Int
) {

    private companion object {
        const val TAG = "TlsRelay"
        const val BUFFER_SIZE = 64 * 1024
        const val HANDSHAKE_TIMEOUT_MS = 15_000
        const val CONNECT_TIMEOUT_MS = 5_000
        const val MAX_HEADER_BYTES = 64 * 1024
    }

    /** Connections that are open now, so [stop] can close them all. */
    private val open = Collections.newSetFromMap(ConcurrentHashMap<Socket, Boolean>())

    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    fun start(scope: CoroutineScope) {
        if (acceptJob != null) return

        val server = sslContext.serverSocketFactory.createServerSocket()
        server.reuseAddress = true
        server.bind(InetSocketAddress("0.0.0.0", listenPort))
        serverSocket = server

        acceptJob = scope.launch(Dispatchers.IO) {
            Log.d(TAG, "TLS relay listening on $listenPort")
            while (isActive) {
                val client = try {
                    server.accept()
                } catch (e: IOException) {
                    null
                } ?: continue

                open.add(client)
                scope.launch(Dispatchers.IO) {
                    try {
                        handle(client)
                    } catch (e: Exception) {
                        Log.d(TAG, "TLS connection closed", e)
                    } finally {
                        open.remove(client)
                        runCatching { client.close() }
                    }
                }
            }
        }
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        open.forEach { socket -> runCatching { socket.close() } }
        open.clear()
    }

    private suspend fun handle(client: Socket) = coroutineScope {
        (client as? SSLSocket)?.let { tls ->
            tls.soTimeout = HANDSHAKE_TIMEOUT_MS
            tls.startHandshake()
            tls.soTimeout = 0
        }

        val upstream = Socket()
        try {
            upstream.connect(InetSocketAddress("127.0.0.1", targetPort), CONNECT_TIMEOUT_MS)
        } catch (e: Exception) {
            upstream.close()
            throw e
        }

        // Each direction closes its own socket when it ends, so the other side stops too.
        // The client-to-phone direction adds forwarding headers so the server knows
        // the link is HTTPS and which real client IP owns each PIN lockout.
        val clientIp = runCatching { client.inetAddress?.hostAddress }.getOrNull().orEmpty()
        val up = launch(Dispatchers.IO) { copyRequests(client, upstream, clientIp) }
        val down = launch(Dispatchers.IO) { copy(upstream, client) }
        up.invokeOnCompletion { runCatching { upstream.close() } }
        down.invokeOnCompletion { runCatching { client.close() } }
        up.join()
        down.join()
        runCatching { upstream.close() }
    }

    /**
     * Forwards HTTP requests and adds X-Forwarded-Proto / X-Forwarded-For to each
     * header block. Bodies with Content-Length are copied exactly; chunked or unframed
     * bodies fall through to a raw copy so no bytes are lost.
     */
    private fun copyRequests(from: Socket, to: Socket, clientIp: String) {
        try {
            val input = from.getInputStream()
            val output = to.getOutputStream()
            val header = ByteArrayOutputStream()
            while (true) {
                header.reset()
                var matched = 0
                while (matched < 4) {
                    val b = input.read()
                    if (b < 0) {
                        if (header.size() > 0) {
                            output.write(header.toByteArray())
                            output.flush()
                        }
                        return
                    }
                    header.write(b)
                    matched = when {
                        matched == 0 && b == '\r'.code -> 1
                        matched == 1 && b == '\n'.code -> 2
                        matched == 2 && b == '\r'.code -> 3
                        matched == 3 && b == '\n'.code -> 4
                        b == '\r'.code -> 1
                        else -> 0
                    }
                    if (header.size() > MAX_HEADER_BYTES) {
                        output.write(header.toByteArray())
                        copyRaw(input, output)
                        return
                    }
                }
                val text = header.toString("ISO-8859-1")
                val head = rewriteRelayRequestHead(text, clientIp)
                if (head == null) {
                    output.write(header.toByteArray())
                    copyRaw(input, output)
                    return
                }
                output.write(head.text.toByteArray(Charsets.ISO_8859_1))
                output.flush()
                if (head.chunked) {
                    // Copy the chunk stream exactly, including the final trailer, so the
                    // next keep-alive request starts at a real header boundary and gets
                    // the same trusted forwarding headers too.
                    if (!copyChunked(input, output)) {
                        copyRaw(input, output)
                        return
                    }
                } else if (head.contentLength > 0L) {
                    copyFixed(input, output, head.contentLength)
                } else if (head.contentLength < 0L && head.method != "GET" && head.method != "HEAD") {
                    // A body with no length cannot be framed for the next request.
                    copyRaw(input, output)
                    return
                }
            }
        } catch (e: Exception) {
            // A closed socket on either side is the normal end of a connection.
        }
    }

    /** Copies one HTTP/1.1 chunked body. Returns false when the framing is invalid. */
    private fun copyChunked(input: InputStream, output: OutputStream): Boolean {
        try {
            while (true) {
                val line = readCrlfLine(input) ?: return false
                val sizeText = line.trim().substringBefore(';').trim()
                val size = sizeText.toLongOrNull(16) ?: return false
                if (size < 0L) return false
                output.write(line.toByteArray(Charsets.ISO_8859_1))
                if (size == 0L) {
                    while (true) {
                        val trailer = readCrlfLine(input) ?: return false
                        output.write(trailer.toByteArray(Charsets.ISO_8859_1))
                        if (trailer == "\r\n" || trailer == "\n") break
                    }
                    output.flush()
                    return true
                }
                copyFixed(input, output, size)
                val ending = readExact(input, 2) ?: return false
                output.write(ending)
                output.flush()
            }
        } catch (e: Exception) {
            return false
        }
    }

    private fun readCrlfLine(input: InputStream): String? {
        val line = ByteArrayOutputStream()
        while (line.size() <= 16 * 1024) {
            val b = input.read()
            if (b < 0) return if (line.size() == 0) null else line.toString("ISO-8859-1")
            line.write(b)
            if (b == '\n'.code) return line.toString("ISO-8859-1")
        }
        return null
    }

    private fun readExact(input: InputStream, count: Int): ByteArray? {
        val data = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = input.read(data, offset, count - offset)
            if (read < 0) return null
            offset += read
        }
        return data
    }

    private fun copyFixed(input: InputStream, output: OutputStream, length: Long) {
        val buffer = ByteArray(BUFFER_SIZE)
        var remaining = length
        while (remaining > 0L) {
            val want = minOf(remaining, buffer.size.toLong()).toInt()
            val read = input.read(buffer, 0, want)
            if (read < 0) break
            output.write(buffer, 0, read)
            remaining -= read
        }
        output.flush()
    }

    private fun copyRaw(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(BUFFER_SIZE)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            output.write(buffer, 0, read)
            output.flush()
        }
    }

    private fun copy(from: Socket, to: Socket) {
        val buffer = ByteArray(BUFFER_SIZE)
        try {
            val input = from.getInputStream()
            val output = to.getOutputStream()
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                output.write(buffer, 0, read)
                output.flush()
            }
        } catch (e: Exception) {
            // A closed socket on either side is the normal end of a connection.
        }
    }
}
