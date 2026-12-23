package com.example.kineto.nfc

import android.nfc.cardemulation.HostApduService
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import com.example.kineto.nearby.NearbyTransferManager
import com.example.kineto.network.LanInbox
import com.example.kineto.network.NetworkMonitor
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/**
 * One side of the NFC tap handshake.
 *
 * SELECT AID prepares this phone's Wi-Fi handshake and opens the Send / Receive choice.
 * The reader then writes its own handshake here (UPDATE BINARY style chunks) and reads
 * ours; no file content travels over NFC.
 */
class NfcTapHostApduService : HostApduService() {

    @Volatile
    private var offer: ByteArray = ByteArray(0)

    private val writeLock = Any()
    private val peerFrame = ByteArrayOutputStream()

    @Volatile
    private var promptLaunched = false

    @Volatile
    private var readyDeadline = 0L

    override fun onCreate() {
        super.onCreate()
        // Start warming the LAN receiver before the first APDU arrives, so a cold
        // start has a real address and port to put in the tap handshake.
        NearbyTransferManager.warmUpTapServer(applicationContext)
    }

    override fun processCommandApdu(commandApdu: ByteArray?, extras: Bundle?): ByteArray {
        val apdu = commandApdu ?: return SW_UNKNOWN

        // SELECT AID: prepare our handshake, open the choice sheet and reply with its length.
        if (apdu.size >= 4 && apdu[0] == 0x00.toByte() && apdu[1] == 0xA4.toByte()) {
            if (offer.isEmpty()) {
                if (readyDeadline == 0L) {
                    readyDeadline = SystemClock.elapsedRealtime() + 1_500L
                }
                // The receiver server runs on the same main thread as this callback. Never
                // block waiting for it; ask the reader to hold the tag and retry SELECT
                // while the server starts and binds its real port. If the platform refuses
                // the background start, still answer after a short grace period so both
                // prompts appear.
                val hasLan = runCatching {
                    val monitor = NetworkMonitor(applicationContext)
                    monitor.hasLanAddress() &&
                        !monitor.currentStatus().peerIpAddress.isNullOrBlank()
                }.getOrDefault(false)
                if (hasLan && !LanInbox.serverListening &&
                    SystemClock.elapsedRealtime() < readyDeadline
                ) {
                    NearbyTransferManager.warmUpTapServer(applicationContext)
                    return SW_NOT_READY
                }
                val json = runCatching {
                    NearbyTransferManager.prepareTapOffer(
                        context = applicationContext,
                        waitForServer = false,
                        autoAdvertiseLan = false
                    )
                }.getOrElse {
                    Log.w(TAG, "Could not prepare tap offer", it)
                    JSONObject()
                        .put("d", NearbyTransferManager.localDeviceName())
                        .toString()
                }.ifBlank {
                    JSONObject()
                        .put("d", NearbyTransferManager.localDeviceName())
                        .toString()
                }
                offer = json.toByteArray(Charsets.UTF_8)
            }
            NearbyTransferManager.markTapChoicePending()
            if (!promptLaunched) {
                promptLaunched = true
                TapShareActivity.showChoice(applicationContext)
            }
            return byteArrayOf(
                (offer.size shr 8).toByte(),
                offer.size.toByte(),
                0x90.toByte(),
                0x00
            )
        }

        // UPDATE BINARY-style write: 00 D6 <offset hi> <lo> <len> <data...>
        // The reader sends its own handshake here so either phone can choose Send.
        if (apdu.size >= 5 && apdu[0] == 0x00.toByte() && apdu[1] == WRITE_INS) {
            val offset = ((apdu[2].toInt() and 0xFF) shl 8) or (apdu[3].toInt() and 0xFF)
            val length = apdu[4].toInt() and 0xFF
            if (length <= 0 || apdu.size < 5 + length) return SW_WRONG_OFFSET
            val data = apdu.copyOfRange(5, 5 + length)
            var completed: String? = null
            var accepted = false
            synchronized(writeLock) {
                if (offset == 0) peerFrame.reset()
                if (offset == peerFrame.size()) {
                    peerFrame.write(data)
                    val bytes = peerFrame.toByteArray()
                    if (bytes.size >= 2) {
                        val total = ((bytes[0].toInt() and 0xFF) shl 8) or
                            (bytes[1].toInt() and 0xFF)
                        if (total in 1..4096 && bytes.size >= 2 + total) {
                            completed = String(bytes, 2, total, Charsets.UTF_8)
                            peerFrame.reset()
                        }
                    }
                    accepted = true
                }
            }
            if (!accepted) return SW_WRONG_OFFSET
            completed?.let { NearbyTransferManager.setTapPeerOfferJson(it) }
            return SW_OK
        }

        // READ BINARY-style chunk request: 00 B0 <hi> <lo> 00
        if (apdu.size >= 4 && apdu[0] == 0x00.toByte() && apdu[1] == 0xB0.toByte()) {
            val offset = ((apdu[2].toInt() and 0xFF) shl 8) or (apdu[3].toInt() and 0xFF)
            if (offset >= offer.size) return SW_WRONG_OFFSET
            val end = minOf(offset + CHUNK_SIZE, offer.size)
            return offer.copyOfRange(offset, end) + SW_OK
        }

        return SW_UNKNOWN
    }

    override fun onDeactivated(reason: Int) {
        offer = ByteArray(0)
        synchronized(writeLock) { peerFrame.reset() }
        promptLaunched = false
        readyDeadline = 0L
    }

    private companion object {
        const val TAG = "NfcTap"
        const val CHUNK_SIZE = 120
        val WRITE_INS = 0xD6.toByte()
        val SW_OK = byteArrayOf(0x90.toByte(), 0x00)
        val SW_NOT_READY = byteArrayOf(0x6A.toByte(), 0x88.toByte())
        val SW_UNKNOWN = byteArrayOf(0x6A.toByte(), 0x82.toByte())
        val SW_WRONG_OFFSET = byteArrayOf(0x6B.toByte(), 0x00.toByte())
    }
}
