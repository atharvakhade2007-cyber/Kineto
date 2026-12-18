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
    val pin: String? = null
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

    private const val MAX_ATTEMPTS = 8
    private const val RETRY_DELAY_MS = 100L
    private const val RETRY_WINDOW_MS = 1200L
    private const val IO_TIMEOUT_MS = 400

    /** Returns the peer's advertised name, or null when the tag is not a Kineto phone. */
    fun readOffer(tag: Tag): String? = (read(tag) as? TapReadResult.Ok)?.offer?.name

    /**
     * Reads the handshake with a short retry loop. Two phones touching back-to-back
     * briefly fight over the antenna roles, so a lost tag or empty reply is retried
     * for up to 1.5 seconds before the tap is reported as failed.
     */
    fun read(tag: Tag): TapReadResult {
        if (IsoDep.get(tag) == null) return TapReadResult.NotKineto
        val deadline = SystemClock.elapsedRealtime() + RETRY_WINDOW_MS
        var attempt = 0
        while (attempt < MAX_ATTEMPTS && SystemClock.elapsedRealtime() <= deadline) {
            attempt++
            when (val result = attemptRead(tag)) {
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

    private fun attemptRead(tag: Tag): Attempt {
        val isoDep = IsoDep.get(tag) ?: return Attempt.NotKineto
        return try {
            isoDep.timeout = IO_TIMEOUT_MS
            isoDep.connect()
            val aid = AID.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            val select = byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x00, aid.size.toByte()) +
                aid + byteArrayOf(0x00)
            val header = isoDep.transceive(select)
            if (header.isEmpty()) return Attempt.Retry
            if (!isOk(header)) return Attempt.NotKineto
            if (header.size < 4) return Attempt.Retry

            val length = ((header[0].toInt() and 0xFF) shl 8) or (header[1].toInt() and 0xFF)
            if (length <= 0 || length > 4096) return Attempt.Retry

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
            val pin = json.optString("pin").takeIf { it.isNotBlank() }
            Attempt.Ok(TapOffer(name = name, host = host, port = port, pin = pin))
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

    private fun isOk(response: ByteArray): Boolean {
        if (response.size < 2) return false
        val statusWord = ((response[response.size - 2].toInt() and 0xFF) shl 8) or
            (response[response.size - 1].toInt() and 0xFF)
        return statusWord == 0x9000
    }
}
