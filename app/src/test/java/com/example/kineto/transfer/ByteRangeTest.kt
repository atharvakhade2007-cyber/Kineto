package com.example.kineto.transfer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ByteRangeTest {

    @Test
    fun parsesClosedAndOpenRanges() {
        assertEquals(0L to 99L, ByteRange.parse("bytes=0-99", 100L))
        assertEquals(90L to 99L, ByteRange.parse("bytes=90-", 100L))
        assertEquals(90L to 99L, ByteRange.parse("bytes=-10", 100L))
        assertEquals(50L to 99L, ByteRange.parse("bytes=50-500", 100L))
        assertEquals(0L to 99L, ByteRange.parse("Bytes=0-999", 100L))
    }

    @Test
    fun rejectsUnsatisfiableOrMalformedRanges() {
        assertNull(ByteRange.parse(null, 100L))
        assertNull(ByteRange.parse("", 100L))
        assertNull(ByteRange.parse("bytes=0-10", 0L))
        assertNull(ByteRange.parse("items=0-10", 100L))
        assertNull(ByteRange.parse("bytes=100-", 100L))
        assertNull(ByteRange.parse("bytes=50-10", 100L))
        assertNull(ByteRange.parse("bytes=-0", 100L))
        assertNull(ByteRange.parse("bytes=abc-def", 100L))
    }

    @Test
    fun seekOffsetAddsDescriptorBaseWithoutOverflow() {
        assertEquals(0L, ByteRange.seekOffset(0L, 0L))
        assertEquals(524_288_000L, ByteRange.seekOffset(0L, 524_288_000L))
        assertEquals(1_024L, ByteRange.seekOffset(1_024L, 0L))
        assertEquals(1_024L + 524_288_000L, ByteRange.seekOffset(1_024L, 524_288_000L))
        assertNull(ByteRange.seekOffset(-1L, 10L))
        assertNull(ByteRange.seekOffset(0L, -1L))
        assertNull(ByteRange.seekOffset(Long.MAX_VALUE, 1L))
    }

    @Test
    fun farSeekInsideKnownLargeFileIsSatisfiable() {
        val total = 1_300_000_000L
        // 20%, 50% and 90% seeks parse as valid ranges even before those bytes are cached.
        assertEquals(260_000_000L to 260_524_287L, ByteRange.parse("bytes=260000000-260524287", total))
        assertEquals(650_000_000L to total - 1L, ByteRange.parse("bytes=650000000-", total))
        assertEquals(1_170_000_000L to 1_170_000_511L, ByteRange.parse("bytes=1170000000-1170000511", total))
        // Only a start at/after the known file size is unsatisfiable.
        assertNull(ByteRange.parse("bytes=" + total + "-", total))
    }
}
