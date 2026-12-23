package com.example.kineto.viewmodel

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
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
    val pendingImportCount: StateFlow<Int> = TransferQueueRepository.pendingImports
    val sessionPin: StateFlow<String> = TransferQueueRepository.sessionPin
    val isServerRunning: StateFlow<Boolean> = TransferQueueRepository.serverRunning
    val tlsError: StateFlow<String?> = TransferQueueRepository.tlsError
    val keepAfterDownload: StateFlow<Boolean> = AppPreferences.keepAfterDownload
    val useHttps: StateFlow<Boolean> = AppPreferences.useHttps
    val httpsEnabled: StateFlow<Boolean> = AppPreferences.useHttps

    private val _connectionStatus = MutableStateFlow(NetworkMonitor.ConnectionStatus())
    val connectionStatus: StateFlow<NetworkMonitor.ConnectionStatus> = _connectionStatus.asStateFlow()

    /** One-shot counter used by the home-screen widget to arm Tap in one touch. */
    private val _tapArmRequest = MutableStateFlow(0)
    val tapArmRequest: StateFlow<Int> = _tapArmRequest.asStateFlow()

    fun requestTapArm() {
        _tapArmRequest.value += 1
    }

    fun consumeTapArmRequest() {
        _tapArmRequest.value = 0
    }

    /** True while a cable is in and a PC has negotiated the link. */
    private val _usbConnected = MutableStateFlow(false)
    val usbConnected: StateFlow<Boolean> = _usbConnected.asStateFlow()

    /** Previous PC-link state, so USB/tethering events only act on real transitions. */
    private val _pcLinkActive = MutableStateFlow(false)
    private val pcLinkLock = Any()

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
            syncPcLink(appContext, UsbLink.isConnected(appContext), status.isUsbTethering)
        }
    }

    /** Reads metadata from a content URI and adds the file to the queue. */
    fun enqueue(
        context: Context,
        uri: Uri,
        mimeType: String?,
        source: String = QueuedItem.SOURCE_PHONE,
        shared: Boolean = false
    ) {
        val key = uri.toString()
        if (key in pendingShares) return
        if (TransferQueueRepository.queue.value.any { it.contentUri == uri }) return

        pendingShares += key
        TransferQueueRepository.beginImport()
        val appContext = context.applicationContext
        viewModelScope.launch {
            try {
                val item = withContext(Dispatchers.IO) {
                    readMetadata(appContext, uri, mimeType, source, shared)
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
                TransferQueueRepository.endImport()
            }
        }
    }

    /**
     * Saves text that was shared into the app as a small .txt file, then queues it. The
     * rest of the app treats it like any other file.
     */
    fun enqueueText(context: Context, text: String) {
        val appContext = context.applicationContext
        TransferQueueRepository.beginImport()
        viewModelScope.launch {
            try {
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
                        contentUri = Uri.fromFile(file),
                        shared = true
                    )
                }
                TransferQueueRepository.enqueue(item)
            } finally {
                TransferQueueRepository.endImport()
            }
        }
    }

    /** Adds a file the app made itself, such as a folder packed into one .zip. */
    fun enqueueCreated(
        uri: Uri,
        name: String,
        size: Long,
        mimeType: String,
        source: String = QueuedItem.SOURCE_PHONE,
        shared: Boolean = false
    ) {
        TransferQueueRepository.enqueue(
            QueuedItem(
                fileName = name,
                mimeType = mimeType,
                sizeBytes = size,
                contentUri = uri,
                source = source,
                shared = shared
            )
        )
    }

    /** Clears the Phone tab scope only; PC-tab manual items stay isolated. */
    fun clearQueue() {
        TransferQueueRepository.clearSource(QueuedItem.SOURCE_PHONE)
    }

    /** Clears the PC section without touching phone-to-phone items. */
    fun clearPcQueue() {
        TransferQueueRepository.clearSource(QueuedItem.SOURCE_PC)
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
     * Re-reads the PC link state. The server auto-starts only when a PC data link
     * (USB configured host) or USB tethering is active, and stops when both go away.
     */
    fun refreshUsbState(context: Context) {
        val appContext = context.applicationContext
        val usb = UsbLink.isConnected(appContext)
        val tethering = UsbLink.isUsbTethering(appContext)
        syncPcLink(appContext, usb, tethering)
    }

    /**
     * Applies a PC-link transition. Manual starts/stops are left alone while the PC
     * link state is unchanged; a real USB/tethering connect or disconnect overrides
     * manual state.
     */
    private fun syncPcLink(context: Context, usbConnected: Boolean, usbTethering: Boolean) {
        // A plain USB cable never starts the Wi-Fi server. Only an active USB/RNDIS
        // tethering interface starts the wired server.
        val wired = usbTethering
        var startAuto = false
        var stopAuto = false
        synchronized(pcLinkLock) {
            val previous = _pcLinkActive.value
            _usbConnected.value = usbConnected
            _pcLinkActive.value = wired
            if (wired && !previous) {
                startAuto = true
            } else if (!wired && previous) {
                stopAuto = true
            }
        }
        if (usbConnected && !wired) {
            KinetoServerService.notifyUsbTetherPrompt(context)
        } else {
            KinetoServerService.clearUsbTetherPrompt(context)
        }
        when {
            startAuto -> {
                Log.d(TAG, "Wired link up, starting server")
                if (!TransferQueueRepository.serverRunning.value) {
                    startServer(context)
                }
            }
            stopAuto -> {
                Log.d(TAG, "Wired link down, stopping server")
                if (TransferQueueRepository.serverRunning.value) {
                    stopServer(context)
                }
            }
        }
    }

    fun setKeepAfterDownload(context: Context, enabled: Boolean) {
        AppPreferences.setKeepAfterDownload(context, enabled)
    }

    fun setUseHttps(context: Context, enabled: Boolean) {
        AppPreferences.setUseHttps(context, enabled)
    }

    fun startServer(context: Context) {
        KinetoServerService.startPc(context)
    }

    fun stopServer(context: Context) {
        KinetoServerService.stopPc(context)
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

    private fun readMetadata(
        context: Context,
        uri: Uri,
        mimeType: String?,
        source: String,
        shared: Boolean = false
    ): QueuedItem {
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
        // the queue still works after the task or process goes away. Incognito skips
        // both the persisted grant and the private copy, so nothing is left on disk.
        var storedUri = uri
        if (!AppPreferences.isIncognito(context) && !OutboxStore.retainAccess(context, uri)) {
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
            contentUri = storedUri,
            source = source,
            shared = shared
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
