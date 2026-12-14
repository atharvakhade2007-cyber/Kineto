package com.example.kineto.service

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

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
        val up = launch(Dispatchers.IO) { copy(client, upstream) }
        val down = launch(Dispatchers.IO) { copy(upstream, client) }
        up.invokeOnCompletion { runCatching { upstream.close() } }
        down.invokeOnCompletion { runCatching { client.close() } }
        up.join()
        down.join()
        runCatching { upstream.close() }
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
