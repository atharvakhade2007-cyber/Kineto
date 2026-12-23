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
}
