package com.example.kineto.nearby

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.OpenableColumns
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.kineto.discovery.VisibilityTileService
import com.example.kineto.model.QueuedItem
import com.example.kineto.network.LanDiscovery
import com.example.kineto.network.LanInbox
import com.example.kineto.repository.HistoryStore
import com.example.kineto.network.LanPeer
import com.example.kineto.network.LanSender
import com.example.kineto.network.NetworkMonitor
import com.example.kineto.prefs.AppPreferences
import com.example.kineto.repository.TransferQueueRepository
import com.example.kineto.service.KinetoServerService
import com.example.kineto.transfer.OverlayHudService
import com.example.kineto.transfer.PortalWarp
import com.example.kineto.transfer.TransferFlowDirection
import com.example.kineto.transfer.TransferFormat
import com.example.kineto.transfer.TransferRateWindow
import com.example.kineto.transfer.UnifiedTransfers
import com.example.kineto.widget.KinetoWidgetProvider
import com.example.kineto.transfer.TransferSession
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsClient
import com.google.android.gms.nearby.connection.ConnectionsStatusCodes
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import org.json.JSONObject
import java.security.SecureRandom
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

    internal class NearbyOutgoingPayload(
        val payload: Payload,
        val descriptor: ParcelFileDescriptor?,
        val tempFile: File?
    )

    /** A payload that was opened successfully and is ready to send. */
    internal class NearbyPreparedSend(
        val name: String,
        val size: Long,
        val outgoing: NearbyOutgoingPayload
    )

    /**
     * Nearby streams FILE payloads itself, which needs seekable storage. Document
     * providers can hand out pipes, so those are copied to the cache first.
     */
    internal fun openNearbyPayload(context: Context, uri: Uri): NearbyOutgoingPayload? {
        val descriptor = try {
            context.contentResolver.openFileDescriptor(uri, "r")
        } catch (e: Exception) {
            Log.w("NearbyTransfer", "Could not open $uri", e)
            null
        }
        if (descriptor != null) {
            val size = runCatching { descriptor.statSize }.getOrDefault(-1L)
            if (size >= 0L) {
                val payload = try {
                    Payload.fromFile(descriptor)
                } catch (e: Exception) {
                    Log.w("NearbyTransfer", "Could not build payload for $uri", e)
                    runCatching { descriptor.close() }
                    return null
                }
                return NearbyOutgoingPayload(payload, descriptor, null)
            }
            runCatching { descriptor.close() }
        }

        val temp = try {
            val file = File.createTempFile("share-", ".tmp", context.cacheDir)
            context.contentResolver.openInputStream(uri)?.use { input ->
                file.outputStream().use { output -> input.copyTo(output, 256 * 1024) }
            } ?: return null
            file
        } catch (e: Exception) {
            Log.w("NearbyTransfer", "Could not copy $uri to cache", e)
            return null
        }
        if (temp.length() <= 0L) {
            temp.delete()
            return null
        }
        val payload = try {
            Payload.fromFile(temp)
        } catch (e: Exception) {
            Log.w("NearbyTransfer", "Could not build payload for $temp", e)
            temp.delete()
            return null
        }
        return NearbyOutgoingPayload(payload, null, temp)
    }

    internal class NearbyReceivedMeta(
        val name: String,
        val size: Long,
        val direction: TransferFlowDirection,
        val count: Int = 1,
        val batchTotal: Long = 0L,
        val correlationId: String? = null
    )

    internal fun nearbyMetaPayload(
        name: String,
        size: Long,
        direction: TransferFlowDirection,
        index: Int,
        count: Int,
        batchTotal: Long,
        correlationId: String? = null
    ): ByteArray {
        val json = JSONObject()
            .put("n", name)
            .put("s", size)
            .put("d", direction.wire)
            .put("i", index)
            .put("c", count)
            .put("t", batchTotal)
        if (!correlationId.isNullOrBlank()) json.put("sid", correlationId)
        return json.toString().toByteArray(Charsets.UTF_8)
    }

    internal fun parseNearbyMeta(text: String): NearbyReceivedMeta? {
        if (text.startsWith(NearbyTransferManager.NAME_PREFIX)) {
            return NearbyReceivedMeta(
                name = text.removePrefix(NearbyTransferManager.NAME_PREFIX).ifBlank { "received-file" },
                size = 0L,
                direction = TransferFlowDirection.Default
            )
        }
        return runCatching {
            val json = JSONObject(text)
            NearbyReceivedMeta(
                name = json.optString("n").ifBlank { "received-file" },
                size = json.optLong("s", 0L),
                direction = TransferFlowDirection.fromWire(json.optString("d")),
                count = json.optInt("c", 1).coerceAtLeast(1),
                batchTotal = json.optLong("t", 0L),
                correlationId = (json.opt("sid") as? String)
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
            )
        }.getOrNull()
    }

    internal fun nearbyStatusCode(error: Throwable): Int =
        (error as? ApiException)?.statusCode
            ?: error.cause?.let { (it as? ApiException)?.statusCode }
            ?: -1

    internal fun describeNearbyError(error: Throwable): String {
        val code = nearbyStatusCode(error)
        // Play services surfaces radio and permission problems as numeric codes, which
        // meant nothing to the user. Name the switch that actually fixes each one.
        val raw = error.message.orEmpty()
        if (raw.contains("MISSING_PERMISSION", ignoreCase = true) ||
            raw.contains("BLUETOOTH_ADVERTISE", ignoreCase = true)
        ) {
            return "Allow Nearby devices permission, or use Wi-Fi"
        }
        return when (code) {
            // STATUS_RADIO_ERROR: Bluetooth or the Location service is off.
            8007 -> "Turn on Bluetooth and Location, then try again"
            // MISSING_PERMISSION_ACCESS_COARSE_LOCATION: Location is off or denied.
            8034 -> "Allow Location for Kineto (and turn Location on) to find phones"
            // MISSING_PERMISSION_BLUETOOTH_ADVERTISE
            8038 -> "Allow Nearby devices permission, or use Wi-Fi"
            else -> {
                val text = raw.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
                if (code > 0) "$text (code $code)" else text
            }
        }
    }

    internal fun readNearbyMetadata(context: Context, uri: Uri): Pair<String, Long> {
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
            Log.w("NearbyTransfer", "Could not read metadata for $uri", e)
        }
        return name to size
    }
