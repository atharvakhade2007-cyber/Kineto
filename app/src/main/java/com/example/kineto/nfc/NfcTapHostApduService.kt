package com.example.kineto.nfc

import android.nfc.cardemulation.HostApduService
import android.os.Bundle
import android.util.Log
import com.example.kineto.nearby.NearbyTransferManager
import com.example.kineto.transfer.PortalWarp
import com.example.kineto.prefs.AppPreferences

/**
 * Receiving side of the NFC tap handshake.
 *
 * The first SELECT AID opens a short auto-accept window in the transfer manager and returns
 * the beacon length; the reader then pulls the beacon in chunks. Nothing here transfers
 * file data.
 */
class NfcTapHostApduService : HostApduService() {

    @Volatile
    private var offer: ByteArray = ByteArray(0)

    override fun processCommandApdu(commandApdu: ByteArray?, extras: Bundle?): ByteArray {
        val apdu = commandApdu ?: return SW_UNKNOWN

        // SELECT AID: arm the trust window and reply with the beacon length.
        if (apdu.size >= 4 && apdu[0] == 0x00.toByte() && apdu[1] == 0xA4.toByte()) {
            val json = runCatching {
                NearbyTransferManager.prepareTapOffer(applicationContext)
            }.getOrElse {
                Log.w("NfcTap", "Could not prepare tap offer", it)
                org.json.JSONObject()
                    .put("d", NearbyTransferManager.localDeviceName())
                    .toString()
            }.ifBlank {
                org.json.JSONObject()
                    .put("d", NearbyTransferManager.localDeviceName())
                    .toString()
            }
            offer = json.toByteArray(Charsets.UTF_8)
            // NFC tap received: the incoming LAN session gets the Portal Warp.
            AppPreferences.ensureLoaded(applicationContext)
            if (!AppPreferences.disablePeerShareAnimations.value) {
                PortalWarp.markNfcTap(outgoing = false)
            }
            return byteArrayOf(
                (offer.size shr 8).toByte(),
                offer.size.toByte(),
                0x90.toByte(),
                0x00
            )
        }

        // READ BINARY-style chunk request: 00 B0 <hi> <lo> 00
        if (apdu.size >= 4 && apdu[0] == 0x00.toByte() && apdu[1] == 0xB0.toByte()) {
            val offset = ((apdu[2].toInt() and 0xFF) shl 8) or (apdu[3].toInt() and 0xFF)
            if (offset >= offer.size) return SW_WRONG_OFFSET
            val end = minOf(offset + CHUNK_SIZE, offer.size)
            return offer.copyOfRange(offset, end) + byteArrayOf(0x90.toByte(), 0x00)
        }

        return SW_UNKNOWN
    }

    override fun onDeactivated(reason: Int) {
        offer = ByteArray(0)
    }

    private companion object {
        const val CHUNK_SIZE = 120
        val SW_UNKNOWN = byteArrayOf(0x6A.toByte(), 0x82.toByte())
        val SW_WRONG_OFFSET = byteArrayOf(0x6B.toByte(), 0x00.toByte())
    }
}
