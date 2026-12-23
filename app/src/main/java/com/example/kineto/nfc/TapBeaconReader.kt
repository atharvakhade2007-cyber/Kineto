package com.example.kineto.nfc

import android.nfc.Tag
import android.nfc.TagLostException
import android.nfc.tech.IsoDep
import android.os.SystemClock
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException

/** The tiny handshake a Kineto phone serves over card emulation. */
data class TapOffer(
    val name: String,
    val host: String? = null,
    val port: Int = 0,
    val nonce: String? = null
)

sealed class TapReadResult {
    data class Ok(val offer: TapOffer) : TapReadResult()
    object NotKineto : TapReadResult()
    data class Failed(val message: String) : TapReadResult()
}

/**
 * Reads the tiny beacon a Kineto phone serves over card emulation.
 *
 * Only the handshake crosses NFC; files travel over the local network. Shared by reader
 * mode (button in the app) and tag dispatch (a tap while another app is open), so both
 * paths talk to the phone the same way.
 */
object TapBeaconReader {

    /** 6-byte application id our host card emulation service answers to. */
    const val AID = "F04E46435348"

    private const val MAX_ATTEMPTS = 16
    private const val RETRY_DELAY_MS = 120L
    private const val RETRY_WINDOW_MS = 4000L
    private const val IO_TIMEOUT_MS = 1200
    private const val WRITE_CHUNK_SIZE = 120
    private const val WRITE_INS = 0xD6
    private const val SW_NOT_READY = 0x6A88

    /** Returns the peer's advertised name, or null when the tag is not a Kineto phone. */
    fun readOffer(tag: Tag): String? = (read(tag) as? TapReadResult.Ok)?.offer?.name

    /**
     * Reads the handshake with a short retry loop. When [localOfferJson] is given it is
     * written to the other phone first, so both phones can offer Send or Receive.
     */
    fun read(tag: Tag, localOfferJson: String? = null): TapReadResult {
        if (IsoDep.get(tag) == null) return TapReadResult.NotKineto
        val deadline = SystemClock.elapsedRealtime() + RETRY_WINDOW_MS
        var attempt = 0
        while (attempt < MAX_ATTEMPTS && SystemClock.elapsedRealtime() <= deadline) {
            attempt++
            when (val result = attemptRead(tag, localOfferJson)) {
                is Attempt.Ok -> return TapReadResult.Ok(result.offer)
                Attempt.NotKineto -> return TapReadResult.NotKineto
                Attempt.Retry -> Unit
            }
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (attempt >= MAX_ATTEMPTS || remaining <= 0L) break
            Thread.sleep(minOf(RETRY_DELAY_MS, remaining))
        }
        return TapReadResult.Failed("Hold phones back-to-back for 1 second")
    }

    private sealed class Attempt {
        data class Ok(val offer: TapOffer) : Attempt()
        object NotKineto : Attempt()
        object Retry : Attempt()
    }

    private fun attemptRead(tag: Tag, localOfferJson: String?): Attempt {
        val isoDep = IsoDep.get(tag) ?: return Attempt.NotKineto
        return try {
            isoDep.timeout = IO_TIMEOUT_MS
            isoDep.connect()
            val aid = AID.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            val select = byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x00, aid.size.toByte()) +
                aid + byteArrayOf(0x00)
            val header = isoDep.transceive(select)
            if (header.isEmpty()) return Attempt.Retry
            if (statusWord(header) == SW_NOT_READY) return Attempt.Retry
            if (!isOk(header)) return Attempt.NotKineto
            if (header.size < 4) return Attempt.Retry

            val length = ((header[0].toInt() and 0xFF) shl 8) or (header[1].toInt() and 0xFF)
            if (length <= 0 || length > 4096) return Attempt.Retry

            // Send our own handshake so the phone emulating the tag also learns our
            // Wi-Fi address and can show the same Send / Receive choice.
            if (!localOfferJson.isNullOrBlank()) {
                if (!writeLocalOffer(isoDep, localOfferJson)) return Attempt.Retry
            }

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
                if (chunk.isEmpty()) return Attempt.Retry
                if (chunk.size < 3 || !isOk(chunk)) break
                val data = chunk.copyOf(chunk.size - 2)
                if (data.isEmpty()) break
                payload.write(data)
                offset += data.size
            }

            val text = payload.toString("UTF-8")
            if (text.isBlank()) return Attempt.Retry
            val json = runCatching { JSONObject(text) }.getOrNull() ?: return Attempt.Retry
            val name = json.optString("d").takeIf { it.isNotBlank() } ?: return Attempt.NotKineto
            val host = json.optString("ip").takeIf { it.isNotBlank() }
            val port = json.optInt("port", 0)
            val nonce = json.optString("nonce").takeIf { it.isNotBlank() }
            Attempt.Ok(TapOffer(name = name, host = host, port = port, nonce = nonce))
        } catch (e: TagLostException) {
            Attempt.Retry
        } catch (e: IOException) {
            Attempt.Retry
        } catch (e: Exception) {
            Attempt.Retry
        } finally {
            runCatching { isoDep.close() }
        }
    }

    /** Writes our framed handshake in small UPDATE BINARY chunks. */
    private fun writeLocalOffer(isoDep: IsoDep, json: String): Boolean {
        val data = json.toByteArray(Charsets.UTF_8)
        if (data.isEmpty() || data.size > 4096) return false
        val framed = byteArrayOf(
            ((data.size ushr 8) and 0xFF).toByte(),
            (data.size and 0xFF).toByte()
        ) + data
        var offset = 0
        while (offset < framed.size) {
            val end = minOf(offset + WRITE_CHUNK_SIZE, framed.size)
            val chunk = framed.copyOfRange(offset, end)
            val request = byteArrayOf(
                0x00,
                WRITE_INS.toByte(),
                ((offset ushr 8) and 0xFF).toByte(),
                (offset and 0xFF).toByte(),
                chunk.size.toByte()
            ) + chunk
            val response = isoDep.transceive(request)
            if (response.isEmpty() || !isOk(response)) return false
            offset = end
        }
        return true
    }

    private fun statusWord(response: ByteArray): Int {
        if (response.size < 2) return 0
        return ((response[response.size - 2].toInt() and 0xFF) shl 8) or
            (response[response.size - 1].toInt() and 0xFF)
    }

    private fun isOk(response: ByteArray): Boolean = statusWord(response) == 0x9000
}
