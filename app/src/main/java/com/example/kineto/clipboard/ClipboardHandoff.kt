package com.example.kineto.clipboard

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.MessageDigest

/** What [ClipboardHandoff.capture] found on the clipboard. */
enum class CaptureResult { NEW, UNCHANGED, EMPTY, SKIPPED, UNAVAILABLE }

/** Where the current shared text came from. */
enum class ClipboardSource { PHONE, PC, NONE }

/**
 * The one clipboard value the phone and the PC share.
 *
 * [version] goes up on every change, so the browser can tell a new value from the one it
 * already shows. [updatedAtMillis] is used for the "just now" label on both sides.
 */
data class ClipboardState(
    val text: String = "",
    val source: ClipboardSource = ClipboardSource.NONE,
    val updatedAtMillis: Long = 0L,
    val version: Long = 0L
)

/**
 * Holds the text shared between the phone and the PC page.
 *
 * The text lives in memory only: no disk, no log, no cloud. It is cleared when the
 * server stops, when the PIN changes, and when either side asks to clear it.
 */
object ClipboardHandoff {

    /** The PC page can send a longer note; 256 KB is enough and keeps memory small. */
    const val MAX_CHARS = 256 * 1024

    private val _state = MutableStateFlow(ClipboardState())
    val state: StateFlow<ClipboardState> = _state.asStateFlow()

    /** Hash of the last captured text, so the same text is not sent twice. */
    @Volatile
    private var lastHash: String = ""

    /**
     * Reads the clipboard once. [explicit] is a user tap: it also accepts text another
     * app marked as sensitive. Automatic reads skip such text.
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

        val raw = clipText(context, clip) ?: return CaptureResult.EMPTY
        val hash = sha256(raw)
        if (hash == lastHash) return CaptureResult.UNCHANGED

        lastHash = hash
        updateFromPhone(raw)
        return CaptureResult.NEW
    }

    /** Reads the clipboard for the Paste button, without sharing it yet. */
    fun readClipboard(context: Context, explicit: Boolean = true): String? {
        val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return null
        val clip = try {
            manager.primaryClip
        } catch (e: Exception) {
            return null
        } ?: return null
        if (clip.itemCount == 0) return null
        if (!explicit && isSensitive(clip.description)) return null
        return clipText(context, clip)
    }

    /** Stores text the user typed or copied on the phone, for the PC page. */
    fun updateFromPhone(text: String): Boolean {
        val value = text.take(MAX_CHARS)
        if (value.isBlank()) return false
        if (value == _state.value.text && _state.value.source == ClipboardSource.PHONE) {
            return false
        }
        lastHash = sha256(value)
        _state.value = ClipboardState(
            text = value,
            source = ClipboardSource.PHONE,
            updatedAtMillis = System.currentTimeMillis(),
            version = _state.value.version + 1
        )
        return true
    }

    /**
     * Stores text from the PC and writes it to the phone clipboard at once. A running
     * foreground service may call [ClipboardManager.setPrimaryClip], so the user can
     * paste the text in any app without opening Kineto.
     */
    fun updateFromPc(text: String, context: Context) {
        val value = text.take(MAX_CHARS)
        if (value.isBlank()) return
        // The value came from outside, so the capture watchdog must not echo it back.
        lastHash = sha256(value)
        _state.value = ClipboardState(
            text = value,
            source = ClipboardSource.PC,
            updatedAtMillis = System.currentTimeMillis(),
            version = _state.value.version + 1
        )
        copyToPhone(context, value)
    }

    /** Writes [text] to the Android clipboard. Safe to call from any thread. */
    fun copyToPhone(context: Context, text: String) {
        if (text.isBlank()) return
        val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return
        // The clipboard API is happiest on the main thread.
        Handler(Looper.getMainLooper()).post {
            runCatching {
                manager.setPrimaryClip(ClipData.newPlainText("Kineto", text))
            }
        }
    }

    /** Drops the shared text and forgets the last hash, so it can be sent again. */
    fun clear() {
        lastHash = ""
        _state.value = ClipboardState(version = _state.value.version + 1)
    }

    private fun clipText(context: Context, clip: ClipData): String? =
        (0 until clip.itemCount)
            .mapNotNull { index -> clip.getItemAt(index).coerceToText(context)?.toString() }
            .firstOrNull { it.isNotBlank() }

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
