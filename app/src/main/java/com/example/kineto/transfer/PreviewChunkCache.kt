package com.example.kineto.transfer

/**
 * Bounded in-memory chunk store and read-ahead planner for copy-free PC -> phone
 * Preview streaming.
 *
 * Nothing here touches disk: the phone asks the PC browser for byte slices on demand,
 * keeps only a small bounded window in memory, and evicts least-recently-used chunks.
 * Callers must synchronize access to one instance (the coordinator guards each session
 * with its own lock).
 */
class PreviewChunkCache(
    val totalBytes: Long,
    val chunkSize: Int = DEFAULT_CHUNK_SIZE,
    val maxCachedBytes: Long = DEFAULT_MAX_CACHED_BYTES
) {
    init {
        require(totalBytes > 0L) { "totalBytes must be positive" }
        require(chunkSize > 0) { "chunkSize must be positive" }
        require(maxCachedBytes >= chunkSize) { "cache must hold at least one chunk" }
    }

    val chunkCount: Long = (totalBytes + chunkSize - 1L) / chunkSize

    // Access-order LinkedHashMap: iteration starts with the least recently used chunk.
    private val chunks = LinkedHashMap<Long, ByteArray>(16, 0.75f, true)
    private val receivedChunks = HashSet<Long>()

    var cachedBytes: Long = 0L
        private set

    /** Unique bytes ever received from the source, for progress display. */
    var fetchedBytes: Long = 0L
        private set

    val isComplete: Boolean
        get() = receivedChunks.size.toLong() >= chunkCount

    fun chunkStart(index: Long): Long = index * chunkSize.toLong()

    fun chunkEndExclusive(index: Long): Long =
        minOf(totalBytes, chunkStart(index) + chunkSize.toLong())

    fun chunkLength(index: Long): Int {
        if (index < 0L || index >= chunkCount) return 0
        return (chunkEndExclusive(index) - chunkStart(index)).toInt()
    }

    fun contains(index: Long): Boolean = chunks.containsKey(index)

    /** Returns the chunk and marks it as most recently used. */
    fun get(index: Long): ByteArray? = chunks[index]

    /**
     * Stores one full chunk. Rejects unknown indices or wrong lengths so a truncated
     * or oversized upload can never be served as file bytes.
     */
    fun put(index: Long, data: ByteArray): Boolean {
        if (index < 0L || index >= chunkCount) return false
        if (data.size != chunkLength(index)) return false
        val previous = chunks.put(index, data)
        if (previous != null) cachedBytes -= previous.size.toLong()
        cachedBytes += data.size.toLong()
        if (receivedChunks.add(index)) fetchedBytes += data.size.toLong()
        trim()
        return true
    }

    private fun trim() {
        val iterator = chunks.entries.iterator()
        while (cachedBytes > maxCachedBytes && iterator.hasNext()) {
            val entry = iterator.next()
            iterator.remove()
            cachedBytes -= entry.value.size.toLong()
        }
    }

    /**
     * Chunk indices needed for playback at [position]: the chunk containing the
     * position plus a bounded read-ahead window. Never exceeds [chunkCount].
     */
    fun readAheadIndices(position: Long, readAheadBytes: Long): List<Long> {
        if (position < 0L || position >= totalBytes) return emptyList()
        val first = position / chunkSize.toLong()
        val endExclusive = minOf(totalBytes, position + maxOf(1L, readAheadBytes))
        val last = ((endExclusive - 1L) / chunkSize.toLong())
            .coerceAtMost(chunkCount - 1L)
        if (last < first) return emptyList()
        return (first..last).toList()
    }

    companion object {
        const val DEFAULT_CHUNK_SIZE = 512 * 1024
        const val DEFAULT_READ_AHEAD_BYTES = 4L * 1024 * 1024
        const val DEFAULT_MAX_CACHED_BYTES = 16L * 1024 * 1024
        const val DEFAULT_MAX_PENDING_CHUNKS = 12
    }
}
