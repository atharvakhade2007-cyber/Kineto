package com.example.kineto.nfc

import android.nfc.Tag
import android.nfc.tech.IsoDep
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/**
 * Reads the tiny beacon a Kineto phone serves over card emulation.
 *
 * Only the receiver's advertised name crosses NFC; files travel over Nearby Connections.
 * Shared by reader mode (button in the app) and tag dispatch (a tap while another app is
 * open), so both paths talk to the phone the same way.
 */
object TapBeaconReader {

    /** 6-byte application id our host card emulation service answers to. */
    const val AID = "F04E46435348"

    /** Returns the peer's advertised name, or null when the tag is not a Kineto phone. */
    fun readOffer(tag: Tag): String? = runCatching {
        val isoDep = IsoDep.get(tag) ?: return@runCatching null
        isoDep.timeout = 3000
        isoDep.connect()
        try {
            val aid = AID.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            val select = byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x00, aid.size.toByte()) +
                aid + byteArrayOf(0x00)
            val header = isoDep.transceive(select)
            if (!isOk(header)) return@runCatching null

            val length = ((header[0].toInt() and 0xFF) shl 8) or (header[1].toInt() and 0xFF)
            if (length <= 0 || length > 4096) return@runCatching null

            val payload = ByteArrayOutputStream(length)
            var offset = 0
            while (offset < length) {
                val request = byteArrayOf(
                    0x00,
                    0xB0.toByte(),
                    ((offset ushr 8) and 0xFF).toByte(),
                    (offset and 0xFF).toByte(),
                    0x00
                )
                val chunk = isoDep.transceive(request)
                if (chunk.size < 3 || !isOk(chunk)) break
                val data = chunk.copyOf(chunk.size - 2)
                if (data.isEmpty()) break
                payload.write(data)
                offset += data.size
            }

            val text = payload.toString("UTF-8")
            if (text.isBlank()) null else JSONObject(text).optString("d").takeIf { it.isNotBlank() }
        } finally {
            runCatching { isoDep.close() }
        }
    }.getOrNull()

    private fun isOk(response: ByteArray): Boolean {
        if (response.size < 2) return false
        val statusWord = ((response[response.size - 2].toInt() and 0xFF) shl 8) or
            (response[response.size - 1].toInt() and 0xFF)
        return statusWord == 0x9000
    }
}
