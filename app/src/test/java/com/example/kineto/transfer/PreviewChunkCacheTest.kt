package com.example.kineto.transfer

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewChunkCacheTest {

    @Test
    fun chunkBoundsHandlePartialLastChunk() {
        val cache = PreviewChunkCache(totalBytes = 1_300_000_000L, chunkSize = 512 * 1024)
        assertEquals(2480L, cache.chunkCount)
        assertEquals(0L, cache.chunkStart(0L))
        assertEquals(512 * 1024L, cache.chunkEndExclusive(0L))
        assertEquals(512 * 1024, cache.chunkLength(0L))
        val last = cache.chunkCount - 1L
        assertEquals(1_300_000_000L, cache.chunkEndExclusive(last))
        assertTrue(cache.chunkLength(last) in 1..(512 * 1024))
        assertEquals(0, cache.chunkLength(-1L))
        assertEquals(0, cache.chunkLength(cache.chunkCount))
    }

    @Test
    fun putRejectsWrongLengthAndUnknownChunks() {
        val cache = PreviewChunkCache(totalBytes = 10L, chunkSize = 4, maxCachedBytes = 16L)
        // chunks: [0..3] len 4, [4..7] len 4, [8..9] len 2
        assertFalse(cache.put(0L, ByteArray(3)))
        assertFalse(cache.put(3L, ByteArray(2)))
        assertFalse(cache.put(-1L, ByteArray(4)))
        assertTrue(cache.put(0L, byteArrayOf(1, 2, 3, 4)))
        assertTrue(cache.put(2L, byteArrayOf(8, 9)))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), cache.get(0L))
        assertArrayEquals(byteArrayOf(8, 9), cache.get(2L))
        assertEquals(6L, cache.fetchedBytes)
        assertFalse(cache.isComplete)
    }

    @Test
    fun repeatedChunkDoesNotDoubleCountFetchedBytes() {
        val cache = PreviewChunkCache(totalBytes = 8L, chunkSize = 4, maxCachedBytes = 8L)
        assertTrue(cache.put(0L, byteArrayOf(1, 2, 3, 4)))
        assertEquals(4L, cache.fetchedBytes)
        assertTrue(cache.put(0L, byteArrayOf(5, 6, 7, 8)))
        assertEquals(4L, cache.fetchedBytes)
        assertArrayEquals(byteArrayOf(5, 6, 7, 8), cache.get(0L))
    }

    @Test
    fun cacheEvictsLeastRecentlyUsedAndStaysBounded() {
        val cache = PreviewChunkCache(totalBytes = 12L, chunkSize = 4, maxCachedBytes = 8L)
        assertTrue(cache.put(0L, byteArrayOf(0, 0, 0, 0)))
        assertTrue(cache.put(1L, byteArrayOf(1, 1, 1, 1)))
        // Touch chunk 0 so chunk 1 becomes least recently used.
        assertArrayEquals(byteArrayOf(0, 0, 0, 0), cache.get(0L))
        assertTrue(cache.put(2L, byteArrayOf(2, 2, 2, 2)))
        assertTrue(cache.cachedBytes <= 8L)
        assertEquals(8L, cache.cachedBytes)
        assertTrue(cache.contains(0L))
        assertFalse(cache.contains(1L))
        assertTrue(cache.contains(2L))
        // Evicted chunks are not "lost" from fetchedBytes, so progress does not regress.
        assertEquals(12L, cache.fetchedBytes)
        assertTrue(cache.isComplete)
    }

    @Test
    fun readAheadWindowStartsAtCurrentChunkAndIsBounded() {
        val cache = PreviewChunkCache(totalBytes = 1_300_000_000L, chunkSize = 512 * 1024)
        val readAhead = PreviewChunkCache.DEFAULT_READ_AHEAD_BYTES
        // 50% seek requests only chunks around the seek target, never the earlier file.
        val mid = 650_000_000L
        val midChunk = mid / (512 * 1024L)
        val indices = cache.readAheadIndices(mid, readAhead)
        assertEquals(midChunk, indices.first())
        assertTrue(indices.size in 8..9)
        assertTrue(indices.all { it >= midChunk })
        // 90% seek requests only the window at that position and clamps at EOF.
        val late = cache.readAheadIndices(1_170_000_000L, readAhead)
        assertEquals(1_170_000_000L / (512 * 1024L), late.first())
        assertTrue(late.size in 8..9)
        assertTrue(late.all { it < cache.chunkCount })
        val nearEnd = cache.readAheadIndices(1_299_000_000L, readAhead)
        assertEquals(cache.chunkCount - 1L, nearEnd.last())
        // No read-ahead past EOF or for invalid positions.
        assertTrue(cache.readAheadIndices(-1L, readAhead).isEmpty())
        assertTrue(cache.readAheadIndices(1_300_000_000L, readAhead).isEmpty())
        val tiny = PreviewChunkCache(totalBytes = 100L, chunkSize = 32, maxCachedBytes = 64L)
        assertEquals(listOf(0L, 1L, 2L, 3L), tiny.readAheadIndices(0L, readAhead))
    }

    @Test
    fun seekPastReceivedBytesWaitsForTheTargetChunkInsteadOfFailing() {
        // 2000 bytes in 500 byte chunks; only the first chunk has arrived from the PC.
        val cache = PreviewChunkCache(totalBytes = 2000L, chunkSize = 500, maxCachedBytes = 1000L)
        assertTrue(cache.put(0L, ByteArray(500) { 1 }))
        // A 75% seek is past the bytes we have, and inside the file.
        val seek = 1500L
        val needed = cache.readAheadIndices(seek, PreviewChunkCache.DEFAULT_READ_AHEAD_BYTES)
        assertEquals(listOf(3L), needed)
        // The target chunk is not here yet: the stream buffers and does not 416.
        assertFalse(cache.contains(3L))
        assertNull(cache.get(3L))
        // Once the chunk arrives, playback resumes from the exact seek offset.
        val target = ByteArray(500) { 7 }
        assertTrue(cache.put(3L, target))
        assertTrue(cache.contains(3L))
        val offsetInChunk = (seek - cache.chunkStart(3L)).toInt()
        assertEquals(0, offsetInChunk)
        assertArrayEquals(target, cache.get(3L))
        // Only a position at or past the end is truly out of bounds.
        assertTrue(cache.readAheadIndices(2000L, 4L * 1024).isEmpty())
        assertTrue(cache.readAheadIndices(2001L, 4L * 1024).isEmpty())
    }

    @Test
    fun cacheOnlyHoldsBoundedMemoryAcrossManyChunks() {
        val cache = PreviewChunkCache(
            totalBytes = 100L * 1024 * 1024,
            chunkSize = PreviewChunkCache.DEFAULT_CHUNK_SIZE,
            maxCachedBytes = PreviewChunkCache.DEFAULT_MAX_CACHED_BYTES
        )
        for (index in 0L until 100L) {
            val length = cache.chunkLength(index)
            assertTrue(cache.put(index, ByteArray(length)))
            assertTrue(cache.cachedBytes <= PreviewChunkCache.DEFAULT_MAX_CACHED_BYTES)
        }
        // Only the 16 MiB LRU window remains in memory, even after reading 50 MiB.
        assertEquals(PreviewChunkCache.DEFAULT_MAX_CACHED_BYTES, cache.cachedBytes)
        assertTrue(cache.contains(99L))
        assertFalse(cache.contains(0L))
        assertEquals(100L * PreviewChunkCache.DEFAULT_CHUNK_SIZE, cache.fetchedBytes)
    }
}
