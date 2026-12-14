package com.example.kineto.ui.components

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import com.example.kineto.network.LanPeer
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer

/**
 * Phone-to-phone pairing without Bluetooth discovery: the receiving phone shows a code,
 * the sender takes one photo of it, and the normal Wi-Fi send starts.
 *
 * A photo through the system camera app keeps this free of a camera library. It is not a
 * live scanner, so the phone and the code must both stand still for a moment.
 */
object QrPair {

    /** What the receiving phone puts in its code. */
    fun encode(peer: LanPeer): String =
        "kineto://pair?name=" + Uri.encode(peer.name) +
            "&host=" + Uri.encode(peer.host) +
            "&port=" + peer.port

    /** Reads a pairing code from a photo, or null when the photo has no valid code. */
    fun decode(context: Context, photo: Uri): LanPeer? = runCatching {
        val bitmap = context.contentResolver.openInputStream(photo)?.use { input ->
            BitmapFactory.decodeStream(input)
        } ?: return@runCatching null
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return@runCatching null
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val source = RGBLuminanceSource(width, height, pixels)
        val hints = mapOf(DecodeHintType.TRY_HARDER to true)
        val text = MultiFormatReader()
            .decode(BinaryBitmap(HybridBinarizer(source)), hints)
            .text
        parse(text)
    }.getOrNull()

    fun parse(text: String): LanPeer? {
        val uri = runCatching { Uri.parse(text.trim()) }.getOrNull() ?: return null
        if (!uri.scheme.equals("kineto", ignoreCase = true)) return null
        if (!uri.host.equals("pair", ignoreCase = true)) return null
        val host = uri.getQueryParameter("host")?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val port = uri.getQueryParameter("port")?.toIntOrNull()?.takeIf { it in 1..65535 } ?: 8080
        val name = uri.getQueryParameter("name")?.trim()?.takeIf { it.isNotBlank() }
            ?: "Kineto phone"
        return LanPeer(id = host, name = name, host = host, port = port)
    }
}
