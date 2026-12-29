package com.example.kineto.transfer

/**
 * Parses one HTTP "Range: bytes=..." header against a known file size.
 *
 * Returns null when the header is absent or cannot be satisfied. Callers answer with
 * 200 when the header is blank and 416 Requested Range Not Satisfiable when a non-blank
 * header returns null.
 */
object ByteRange {

    fun parse(header: String?, totalSize: Long): Pair<Long, Long>? {
        if (header.isNullOrBlank() || totalSize <= 0L) return null
        val value = header.trim()
        if (!value.startsWith("bytes=", ignoreCase = true)) return null
        val spec = value.substring(6).substringBefore(',').trim()
        if (spec.isEmpty()) return null
        val dash = spec.indexOf('-')
        if (dash < 0) return null
        val startText = spec.substring(0, dash).trim()
        val endText = spec.substring(dash + 1).trim()

        if (startText.isEmpty()) {
            // "bytes=-500" means the last 500 bytes.
            if (endText.isEmpty()) return null
            val suffix = endText.toLongOrNull() ?: return null
            if (suffix <= 0L) return null
            val start = (totalSize - suffix).coerceAtLeast(0L)
            return start to (totalSize - 1L)
        }

        val start = startText.toLongOrNull() ?: return null
        if (start < 0L || start >= totalSize) return null
        val end = if (endText.isEmpty()) {
            totalSize - 1L
        } else {
            endText.toLongOrNull() ?: return null
        }
        if (end < start) return null
        return start to end.coerceAtMost(totalSize - 1L)
    }

    /**
     * Absolute file-descriptor position for a range starting at [start] when the
     * provider's descriptor starts at [baseOffset]. Returns null for a negative offset
     * or an overflow, so callers fail cleanly instead of reading from byte 0.
     */
    fun seekOffset(baseOffset: Long, start: Long): Long? {
        if (baseOffset < 0L || start < 0L) return null
        if (start > Long.MAX_VALUE - baseOffset) return null
        return baseOffset + start
    }
}
