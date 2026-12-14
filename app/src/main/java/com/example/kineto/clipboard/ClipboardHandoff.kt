package com.example.kineto.clipboard

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.MessageDigest

/** What [ClipboardHandoff.capture] found on the clipboard. */
enum class CaptureResult { NEW, UNCHANGED, EMPTY, SKIPPED, UNAVAILABLE }

/**
 * Holds the text the phone sends to the PC page.
 *
 * The text lives in memory only: no disk, no log, no cloud. It is cleared when the
 * server stops, when the PIN changes, and when the PC asks to clear it.
 */
object ClipboardHandoff {

    /** The PC page shows long text in a box; 64 KB is enough and keeps memory small. */
    const val MAX_CHARS = 64 * 1024

    private val _text = MutableStateFlow("")
    val text: StateFlow<String> = _text.asStateFlow()

    private val _at = MutableStateFlow(0L)
    val at: StateFlow<Long> = _at.asStateFlow()

    private val _truncated = MutableStateFlow(false)
    val truncated: StateFlow<Boolean> = _truncated.asStateFlow()

    /** Hash of the last captured text, so the same text is not sent twice. */
    @Volatile
    private var lastHash: String = ""

    /**
     * Reads the clipboard once. [explicit] is the Send to PC button: it also accepts
     * text another app marked as sensitive. Automatic reads skip such text.
     */
    fun capture(context: Context, explicit: Boolean): CaptureResult {
        val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return CaptureResult.UNAVAILABLE
        val clip = try {
            manager.primaryClip
        } catch (e: Exception) {
            return CaptureResult.UNAVAILABLE
        } ?: return CaptureResult.EMPTY
        if (clip.itemCount == 0) return CaptureResult.EMPTY
        if (!explicit && isSensitive(clip.description)) return CaptureResult.SKIPPED

        val raw = (0 until clip.itemCount)
            .mapNotNull { index -> clip.getItemAt(index).coerceToText(context)?.toString() }
            .firstOrNull { it.isNotBlank() }
            ?: return CaptureResult.EMPTY

        val hash = sha256(raw)
        if (hash == lastHash) return CaptureResult.UNCHANGED

        val cut = raw.length > MAX_CHARS
        lastHash = hash
        _text.value = if (cut) raw.take(MAX_CHARS) else raw
        _at.value = System.currentTimeMillis()
        _truncated.value = cut
        return CaptureResult.NEW
    }

    /** Drops the text and forgets the last hash, so the same text can be sent again. */
    fun clear() {
        lastHash = ""
        _text.value = ""
        _at.value = 0L
        _truncated.value = false
    }

    /** Android 13+ marks passwords and other private text; automatic reads skip it. */
    private fun isSensitive(description: ClipDescription?): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        return description?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true
    }

    private fun sha256(value: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
