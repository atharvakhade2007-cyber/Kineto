package com.example.kineto.transfer

import java.util.Locale

/**
 * One formatting spec for every transfer size, speed and time on Android.
 *
 * The PC page in assets/index.html mirrors these rules in its TransferFormat helper.
 * Both sides use SI bytes (1 KB = 1,000 B, 1 MB = 1,000,000 B) and the same adaptive
 * ETA shapes: "<60s" as "42s", "<1h" as "MM:SS", and ">=1h" as "H:MM".
 */
object TransferFormat {

    /** Formats a byte total with SI units. [zeroText] labels a missing or zero value. */
    fun bytes(value: Long, zeroText: String = "0 B"): String {
        if (value <= 0L) return zeroText
        return when {
            value >= 1_000_000_000_000L ->
                "%.1f TB".format(Locale.US, value / 1_000_000_000_000.0)
            value >= 1_000_000_000L ->
                "%.1f GB".format(Locale.US, value / 1_000_000_000.0)
            value >= 1_000_000L ->
                "%.1f MB".format(Locale.US, value / 1_000_000.0)
            value >= 1_000L ->
                "%.1f KB".format(Locale.US, value / 1_000.0)
            else -> "$value B"
        }
    }

    /** Formats a bytes-per-second rate with the same SI base as [bytes]. */
    fun perSecond(bps: Long): String {
        if (bps <= 0L) return "0 MB/s"
        return when {
            bps >= 1_000_000_000L -> {
                val gb = bps / 1_000_000_000.0
                if (gb >= 10.0) "%.0f GB/s".format(Locale.US, gb)
                else "%.1f GB/s".format(Locale.US, gb)
            }
            bps >= 1_000_000L -> {
                val mb = bps / 1_000_000.0
                if (mb >= 100.0) "%.0f MB/s".format(Locale.US, mb)
                else "%.1f MB/s".format(Locale.US, mb)
            }
            bps >= 1_000L -> "%.0f KB/s".format(Locale.US, bps / 1_000.0)
            else -> "$bps B/s"
        }
    }

    /**
     * Universal adaptive ETA text:
     *  - under 60 seconds: "42s"
     *  - under 1 hour: "01:15" (MM:SS)
     *  - 1 hour or more: "6:15" (H:MM)
     */
    fun eta(seconds: Long): String {
        val total = seconds.coerceAtLeast(0L)
        return when {
            total < 60L -> "${total}s"
            total < 3600L -> "%02d:%02d".format(Locale.US, total / 60L, total % 60L)
            else -> "%d:%02d".format(Locale.US, total / 3600L, (total % 3600L) / 60L)
        }
    }

    /**
     * ETA in whole seconds, or null while the speed is not reliable yet. The result is
     * capped at 7 days so a tiny speed sample can never print an absurd number.
     */
    fun etaSeconds(remainingBytes: Long, speedBps: Long): Long? {
        if (speedBps <= 0L) return null
        val remaining = remainingBytes.coerceAtLeast(0L)
        if (remaining <= 0L) return 0L
        val raw = remaining.toDouble() * 1000.0 / speedBps.toDouble()
        if (!raw.isFinite()) return null
        return raw.toLong().coerceIn(1L, 7L * 24L * 3600L)
    }
}

/**
 * Clamped rolling speed window. Samples older than [windowMs] drop out, tiny or
 * backwards clock/byte deltas are ignored, a long gap clears stale samples, and the
 * result stays within [0, maxSpeedBps]. It returns 0 (not a bogus speed) until at least
 * [minSamples] samples span [minSpanMs], so callers can show "Calculating...".
 */
class TransferRateWindow(
    private val minSpanMs: Long = 500L,
    private val minSamples: Int = 3,
    private val windowMs: Long = 3_000L,
    private val maxSampleGapMs: Long = 5_000L,
    private val minStepMs: Long = 80L,
    private val maxSpeedBps: Long = 10_000_000_000L
) {
    private data class Sample(val atMs: Long, val bytes: Long)

    private val samples = ArrayDeque<Sample>()
    private var lastBytes = -1L

    @Synchronized
    fun add(atMs: Long, bytes: Long): Long {
        val value = bytes.coerceAtLeast(0L)
        if (lastBytes >= 0L && value < lastBytes) samples.clear()
        lastBytes = value
        val last = samples.lastOrNull()
        if (last != null) {
            val dt = atMs - last.atMs
            if (dt <= 0L || dt < minStepMs) return currentSpeedLocked()
            if (dt > maxSampleGapMs) samples.clear()
        }
        samples.addLast(Sample(atMs, value))
        while (samples.size > 2 && atMs - samples.first().atMs > windowMs) {
            samples.removeFirst()
        }
        while (samples.size > 16) samples.removeFirst()
        return currentSpeedLocked()
    }

    @Synchronized
    fun currentSpeed(): Long = currentSpeedLocked()

    @Synchronized
    fun reset() {
        samples.clear()
        lastBytes = -1L
    }

    @Synchronized
    fun sampleCount(): Int = samples.size

    private fun currentSpeedLocked(): Long {
        if (samples.size < minSamples) return 0L
        val first = samples.first()
        val last = samples.last()
        val span = last.atMs - first.atMs
        if (span < minSpanMs) return 0L
        val delta = last.bytes - first.bytes
        if (delta <= 0L) return 0L
        val speed = delta.toDouble() * 1000.0 / span.toDouble()
        if (!speed.isFinite()) return 0L
        return speed.toLong().coerceIn(0L, maxSpeedBps)
    }
}
