package com.example.kineto.viewmodel

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.kineto.clipboard.ClipboardHandoff
import com.example.kineto.model.QueuedItem
import com.example.kineto.network.LanInbox
import com.example.kineto.network.NetworkMonitor
import com.example.kineto.network.UsbLink
import com.example.kineto.prefs.AppPreferences
import com.example.kineto.repository.OutboxStore
import com.example.kineto.repository.TransferQueueRepository
import com.example.kineto.service.KinetoServerService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * ViewModel for the share queue and the embedded Ktor server.
 *
 * The queue, PIN and server-running flag live in [TransferQueueRepository] so the
 * foreground service, this ViewModel and the UI always observe the same state.
 */
class QueueViewModel : ViewModel() {

    private companion object {
        const val TAG = "QueueViewModel"
        const val SERVER_PORT = KinetoServerService.PORT
    }

    val queue: StateFlow<List<QueuedItem>> = TransferQueueRepository.queue
    val queuePaused: StateFlow<Boolean> = TransferQueueRepository.paused
    val sessionPin: StateFlow<String> = TransferQueueRepository.sessionPin
    val isServerRunning: StateFlow<Boolean> = TransferQueueRepository.serverRunning
    val autoStartServer: StateFlow<Boolean> = AppPreferences.autoStartServer
    val usbOnlyServer: StateFlow<Boolean> = AppPreferences.usbOnlyServer
    val keepAfterDownload: StateFlow<Boolean> = AppPreferences.keepAfterDownload
    val useHttps: StateFlow<Boolean> = AppPreferences.useHttps
    val httpsEnabled: StateFlow<Boolean> = AppPreferences.useHttps

    private val _connectionStatus = MutableStateFlow(NetworkMonitor.ConnectionStatus())
    val connectionStatus: StateFlow<NetworkMonitor.ConnectionStatus> = _connectionStatus.asStateFlow()

    /** True while a cable is in and a PC has negotiated the link. */
    private val _usbConnected = MutableStateFlow(false)
    val usbConnected: StateFlow<Boolean> = _usbConnected.asStateFlow()

    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var connectivityManager: ConnectivityManager? = null

    /** Original URIs being imported, so two quick shares cannot race into two copies. */
    private val pendingShares = mutableSetOf<String>()

    /**
     * Replaces the old 5 second polling loop: the platform tells us when the network
     * appears or disappears, so the address and banner update immediately.
     */
    fun startNetworkMonitoring(context: Context) {
        if (networkCallback != null) return
        val appContext = context.applicationContext
        val manager = appContext.getSystemService(Context.CONNECTIVITY_SERVICE)
            as? ConnectivityManager
        if (manager == null) {
            refreshConnection(appContext)
            return
        }

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                refreshConnection(appContext)
            }

            override fun onLost(network: Network) {
                refreshConnection(appContext)
            }

            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities
            ) {
                refreshConnection(appContext)
            }
        }

        connectivityManager = manager
        try {
            manager.registerDefaultNetworkCallback(callback)
            networkCallback = callback
        } catch (e: Exception) {
            Log.w(TAG, "Could not register network callback", e)
        }
        refreshConnection(appContext)
    }

    /** Re-reads the network state once; safe to call from the UI's Refresh button. */
    fun refreshConnection(context: Context) {
        val appContext = context.applicationContext
        viewModelScope.launch {
            val status = withContext(Dispatchers.IO) {
                NetworkMonitor(appContext).currentStatus()
            }
            _connectionStatus.value = status
        }
    }

    /** Reads metadata from a content URI and adds the file to the queue. */
    fun enqueue(context: Context, uri: Uri, mimeType: String?) {
        val key = uri.toString()
        if (key in pendingShares) return
        if (TransferQueueRepository.queue.value.any { it.contentUri == uri }) return

        pendingShares += key
        val appContext = context.applicationContext
        viewModelScope.launch {
            try {
                val item = withContext(Dispatchers.IO) {
                    readMetadata(appContext, uri, mimeType)
                }
                val added = TransferQueueRepository.enqueue(item)
                if (!added) {
                    // The same file was already queued; discard the copy made for it.
                    withContext(Dispatchers.IO) {
                        OutboxStore.delete(appContext, item.contentUri)
                    }
                }
            } finally {
                pendingShares -= key
            }
        }
    }

    /**
     * Saves text that was shared into the app as a small .txt file, then queues it. The
     * rest of the app treats it like any other file.
     */
    fun enqueueText(context: Context, text: String) {
        val appContext = context.applicationContext
        viewModelScope.launch {
            val item = withContext(Dispatchers.IO) {
                val dir = File(appContext.noBackupFilesDir, "outbox")
                dir.mkdirs()
                val firstLine = text.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
                val base = firstLine.take(40)
                    .replace(Regex("[\\r\\n\\t\"\\\\:*?<>|]"), "_")
                    .trim()
                    .ifBlank { "Shared text" }
                val file = File(dir, "${UUID.randomUUID()}-$base.txt")
                file.writeText(text)
                QueuedItem(
                    fileName = "$base.txt",
                    mimeType = "text/plain",
                    sizeBytes = file.length(),
                    contentUri = Uri.fromFile(file)
                )
            }
            TransferQueueRepository.enqueue(item)
        }
    }

    /** Adds a file the app made itself, such as a folder packed into one .zip. */
    fun enqueueCreated(uri: Uri, name: String, size: Long, mimeType: String) {
        TransferQueueRepository.enqueue(
            QueuedItem(
                fileName = name,
                mimeType = mimeType,
                sizeBytes = size,
                contentUri = uri
            )
        )
    }

    fun clearQueue() {
        TransferQueueRepository.clear()
    }

    /** Removes one file from the shared list. The original file is never touched. */
    fun removeQueued(id: String) {
        TransferQueueRepository.remove(id)
    }

    /** Lifts a waiting file to the top of the pending list without touching active work. */
    fun moveToTop(id: String) {
        TransferQueueRepository.moveToTop(id)
    }

    /** Pauses or resumes the queue. Completed items stay untouched. */
    fun setQueuePaused(paused: Boolean) {
        TransferQueueRepository.setPaused(paused)
    }

    /** Puts a failed item back in the waiting list. */
    fun retryItem(id: String) {
        TransferQueueRepository.retry(id)
    }

    /** Puts a completed item back in the waiting list for another send. */
    fun requeueItem(id: String) {
        TransferQueueRepository.requeue(id)
    }

    /** Marks one item failed with a short reason. */
    fun markItemFailed(id: String, reason: String) {
        TransferQueueRepository.markFailed(id, reason)
    }

    /**
     * Starts the server on app launch. When "only on USB" is on (the default), the
     * server stays stopped unless a PC has negotiated the USB link.
     */
    fun startServerForLaunch(context: Context) {
        AppPreferences.ensureLoaded(context)
        if (!AppPreferences.autoStartServer.value) return
        if (TransferQueueRepository.serverRunning.value) return
        Log.d(TAG, "Auto-starting server")
        startServer(context)
    }

    /** Re-reads the cable state, for the first frame after a launch. */
    fun refreshUsbState(context: Context) {
        _usbConnected.value = UsbLink.isConnected(context)
    }

    /** Reacts to a cable plug-in or unplug while the app is open. */
    fun onUsbStateChanged(context: Context, connected: Boolean) {
        _usbConnected.value = connected
        AppPreferences.ensureLoaded(context)
        // Unplugging the cable never stops a server that Wi-Fi or hotspot clients use.
        if (!connected) return
        if (!AppPreferences.autoStartServer.value) return
        if (TransferQueueRepository.serverRunning.value) return
        Log.d(TAG, "USB link up, starting server")
        startServer(context)
    }

    fun setUsbOnlyServer(context: Context, enabled: Boolean) {
        // Kept for the stored setting, but it no longer blocks Wi-Fi or hotspot access.
        AppPreferences.setUsbOnlyServer(context, enabled)
    }

    fun setAutoStartServer(context: Context, enabled: Boolean) {
        AppPreferences.setAutoStartServer(context, enabled)
        if (!enabled) return
        // Turning the server switch on brings the server up right away.
        if (!TransferQueueRepository.serverRunning.value) startServer(context)
    }

    fun setKeepAfterDownload(context: Context, enabled: Boolean) {
        AppPreferences.setKeepAfterDownload(context, enabled)
    }

    fun setUseHttps(context: Context, enabled: Boolean) {
        AppPreferences.setUseHttps(context, enabled)
    }

    fun startServer(context: Context) {
        val intent = Intent(context, KinetoServerService::class.java)
            .setAction(KinetoServerService.ACTION_START)
            .putExtra(KinetoServerService.EXTRA_ALLOW_PC, true)
        ContextCompat.startForegroundService(context.applicationContext, intent)
    }

    fun stopServer(context: Context) {
        val intent = Intent(context, KinetoServerService::class.java)
            .setAction(KinetoServerService.ACTION_STOP)
        try {
            context.applicationContext.startService(intent)
        } catch (e: Exception) {
            Log.w(TAG, "Could not stop service", e)
        }
        TransferQueueRepository.setServerRunning(false)
    }

    fun regeneratePin() {
        TransferQueueRepository.regeneratePin()
        // Text that was ready for the old PIN must not stay on the page.
        ClipboardHandoff.clear()
    }

    /** Builds the browser URL the PC should open, or null when not reachable. */
    fun serverUrl(
        status: NetworkMonitor.ConnectionStatus,
        httpsEnabled: Boolean = useHttps.value,
        httpPort: Int = LanInbox.activePort
    ): String? {
        val ip = status.ipAddress ?: return null
        // HTTPS ends on a different port, so the link must carry that port.
        val port = if (httpsEnabled) KinetoServerService.HTTPS_PORT else httpPort
        val scheme = if (httpsEnabled) "https" else "http"
        return "$scheme://$ip:$port"
    }

    private fun readMetadata(context: Context, uri: Uri, mimeType: String?): QueuedItem {
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "file"
        var size = 0L

        try {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIndex >= 0 && !cursor.isNull(nameIndex)) {
                        cursor.getString(nameIndex)?.let { name = it }
                    }
                    val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                        size = cursor.getLong(sizeIndex)
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not read metadata for $uri", e)
        }

        // Share sheets often send "*/*" or "image/*". Prefer the concrete type the
        // provider reports for this URI, and never store a wildcard in the queue.
        val resolvedType = try {
            context.contentResolver.getType(uri)
        } catch (e: Exception) {
            null
        }
        val type = (resolvedType ?: mimeType)
            ?.takeIf { it.isNotBlank() && it != "*/*" && !it.endsWith("/*") }
            ?: "application/octet-stream"

        // Share intents usually grant only temporary access. Keep a private copy so
        // the queue still works after the task or process goes away.
        var storedUri = uri
        if (!OutboxStore.retainAccess(context, uri)) {
            val copy = OutboxStore.copy(context, uri, name)
            if (copy != null) {
                storedUri = copy
                copy.path?.let { path -> size = File(path).length() }
            }
        }

        return QueuedItem(
            fileName = name,
            mimeType = type,
            sizeBytes = size,
            contentUri = storedUri
        )
    }

    override fun onCleared() {
        val callback = networkCallback
        if (callback != null) {
            try {
                connectivityManager?.unregisterNetworkCallback(callback)
            } catch (_: Exception) {
            }
        }
        networkCallback = null
        connectivityManager = null
        super.onCleared()
    }
}
