package com.example.kineto.transfer

import java.io.File
import java.util.Properties
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Pure, unit-testable contracts shared by the PC browser protocol, the Ktor server
 * and the phone UI. Keeping these rules free of Android types lets fault-injection
 * tests cover duplicate prompts, resume sidecars, orphan sweeps and keyed transfers.
 */

enum class DuplicateChoice(val wire: String) {
    AUTO_RENAME("auto"),
    OVERWRITE("overwrite"),
    SKIP("skip");

    companion object {
        fun parse(raw: String?): DuplicateChoice = when (raw?.trim()?.lowercase()) {
            "overwrite" -> OVERWRITE
            "skip" -> SKIP
            else -> AUTO_RENAME
        }
    }
}

object DuplicateNaming {
    /** "report.pdf", 2 -> "report (2).pdf". */
    fun indexed(name: String, index: Int): String {
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        return "$base ($index)$ext"
    }

    /** Deterministic first free name: original, then "name (1)", "name (2)"... */
    fun uniqueName(name: String, taken: Set<String>): String {
        if (name !in taken) return name
        var index = 1
        while (indexed(name, index) in taken) index++
        return indexed(name, index)
    }
}

/**
 * Tracks pending duplicate prompts with a bounded TTL. A pending prompt that is not
 * answered in time deterministically resolves to AUTO_RENAME, so the receiver never
 * hangs or silently overwrites a file.
 */
class DuplicatePromptRegistry(private val ttlMs: Long = DEFAULT_TTL_MS) {

    data class Prompt(val id: String, val name: String, val expiresAt: Long, val ttlMs: Long)

    private data class Pending(
        val prompt: Prompt,
        val createdAt: Long,
        var choice: DuplicateChoice? = null
    )

    private val pending = LinkedHashMap<String, Pending>()

    @Synchronized
    fun ask(name: String, now: Long, id: String = UUID.randomUUID().toString()): Prompt {
        expire(now)
        val prompt = Prompt(id, name, now + ttlMs, ttlMs)
        pending[id] = Pending(prompt, now)
        return prompt
    }

    @Synchronized
    fun resolve(id: String, choice: DuplicateChoice, now: Long): Boolean {
        expire(now)
        val entry = pending[id] ?: return false
        if (entry.choice != null) return false
        entry.choice = choice
        return true
    }

    /**
     * Returns the effective decision for [id]: null when unknown or still pending
     * within the TTL, and AUTO_RENAME once the TTL elapsed without an answer.
     */
    @Synchronized
    fun choiceOf(id: String, now: Long): DuplicateChoice? {
        val entry = pending[id] ?: return null
        entry.choice?.let { return it }
        if (now - entry.createdAt >= entry.prompt.ttlMs) {
            entry.choice = DuplicateChoice.AUTO_RENAME
            return DuplicateChoice.AUTO_RENAME
        }
        return null
    }

    @Synchronized
    fun pendingPrompt(now: Long): Prompt? {
        expire(now)
        return pending.values.firstOrNull { it.choice == null }?.prompt
    }

    @Synchronized
    fun forget(id: String) {
        pending.remove(id)
    }

    /** Timed-out pending prompts are fixed to AUTO_RENAME; returns how many expired. */
    @Synchronized
    fun expire(now: Long): Int {
        var count = 0
        pending.values.forEach { entry ->
            if (entry.choice == null && now - entry.createdAt >= entry.prompt.ttlMs) {
                entry.choice = DuplicateChoice.AUTO_RENAME
                count++
            }
        }
        // Drop settled prompt records after another TTL so memory stays bounded.
        val iterator = pending.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next().value
            if (entry.choice != null && now - entry.createdAt >= entry.prompt.ttlMs * 4) {
                iterator.remove()
            }
        }
        return count
    }

    @Synchronized
    fun clear() {
        pending.clear()
    }

    companion object {
        const val DEFAULT_TTL_MS = 15_000L
    }
}

/** Shared video detection so the phone and the PC page never disagree on video-like files. */
object VideoRules {
    val VIDEO_EXTENSIONS = setOf(
        "mp4", "mkv", "mov", "avi", "webm", "m4v", "3gp", "wmv", "flv", "mpeg", "mpg", "ts"
    )

    fun isVideoLike(fileName: String, mimeType: String = ""): Boolean {
        val ext = fileName.trim().lowercase().substringAfterLast('.', "")
        val mime = mimeType.trim().lowercase()
        return mime.startsWith("video/") || ext in VIDEO_EXTENSIONS
    }
}

/**
 * Range/whole-file classification shared by HEAD and GET /api/download so a bounded
 * 206 response is never mistaken for a cancelled whole-file download or promoted to done.
 */
object TransferRanges {
    fun isWholeFile(range: Pair<Long, Long>?, totalSize: Long): Boolean =
        range == null || (totalSize > 0L && range.first == 0L && range.second == totalSize - 1L)

    fun isCompletedWhole(wholeRequest: Boolean, totalSize: Long, sentBytes: Long): Boolean =
        wholeRequest && if (totalSize > 0L) sentBytes == totalSize else sentBytes > 0L
}

/** Upload phase exposed as `phase` in /api/files; never inferred from 100% bytes. */
object TransferPhase {
    const val RECEIVING = "RECEIVING"
    const val SAVING = "SAVING"
    const val COMMITTING = "COMMITTING"

    fun of(status: String): String? = when (status) {
        "RECEIVING", "DOWNLOADING" -> RECEIVING
        "SAVING" -> SAVING
        "COMMITTING" -> COMMITTING
        else -> null
    }

    fun isActiveStatus(status: String): Boolean =
        status == "SENDING" || status == "DOWNLOADING" || status == "RECEIVING" ||
            status == "SAVING" || status == "COMMITTING"
}

/** Sidecar metadata stored beside every resumable `.part` upload file. */
data class UploadPartMeta(
    val uploadKey: String,
    val name: String,
    val sizeBytes: Long,
    val createdAt: Long
)

object UploadParts {
    const val PART_SUFFIX = ".part"
    const val META_SUFFIX = ".meta"

    fun itemIdFor(uploadKey: String): String =
        "upload-" + UUID.nameUUIDFromBytes(uploadKey.toByteArray(Charsets.UTF_8))

    /** Selection/content identity: same file re-selected keeps the same key. */
    fun uploadKey(
        clientId: String,
        name: String,
        sizeBytes: Long,
        lastModified: Long = 0L,
        fingerprint: String = ""
    ): String {
        val base = listOf(clientId.trim(), name.trim(), sizeBytes.coerceAtLeast(0L), lastModified.coerceAtLeast(0L))
            .joinToString("|")
        return if (fingerprint.isBlank()) base else "$base|${fingerprint.trim().take(64)}"
    }

    fun partFile(partDir: File, itemId: String): File = File(partDir, "$itemId$PART_SUFFIX")
    fun metaFile(partDir: File, itemId: String): File = File(partDir, "$itemId$META_SUFFIX")

    fun writeMeta(partDir: File, itemId: String, meta: UploadPartMeta): Boolean = try {
        partDir.mkdirs()
        val props = Properties()
        props.setProperty("version", "1")
        props.setProperty("key", meta.uploadKey)
        props.setProperty("name", meta.name)
        props.setProperty("size", meta.sizeBytes.toString())
        props.setProperty("createdAt", meta.createdAt.toString())
        val target = metaFile(partDir, itemId)
        val temp = File(partDir, "$itemId$META_SUFFIX.tmp")
        temp.outputStream().use { props.store(it, "kineto upload part") }
        if (!temp.renameTo(target)) {
            target.delete()
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
        }
        target.exists()
    } catch (_: Exception) {
        false
    }

    fun readMeta(partDir: File, itemId: String): UploadPartMeta? = try {
        val file = metaFile(partDir, itemId)
        if (!file.exists()) null else {
            val props = Properties()
            file.inputStream().use { props.load(it) }
            val key = props.getProperty("key")?.trim().orEmpty()
            val name = props.getProperty("name")?.trim().orEmpty()
            val size = props.getProperty("size")?.toLongOrNull() ?: -1L
            val created = props.getProperty("createdAt")?.toLongOrNull() ?: 0L
            if (key.isEmpty() || name.isEmpty() || size < 0L) null
            else UploadPartMeta(key, name, size, created)
        }
    } catch (_: Exception) {
        null
    }

    fun validate(meta: UploadPartMeta?, uploadKey: String, name: String, sizeBytes: Long): Boolean =
        meta != null && meta.uploadKey == uploadKey && meta.name == name &&
            meta.sizeBytes == sizeBytes && sizeBytes > 0L

    /** Deletes both part and sidecar and reports whether nothing remains on disk. */
    fun deletePartAndMeta(partDir: File, itemId: String): Boolean {
        val part = partFile(partDir, itemId)
        val meta = metaFile(partDir, itemId)
        if (part.exists()) part.delete()
        if (meta.exists()) meta.delete()
        return !part.exists() && !meta.exists()
    }

    /**
     * Removes orphan `.part` / `.meta` files in [partDir] that no queued item owns.
     * Invalid metadata is always swept; unknown orphans are swept once older than
     * [retentionMs]. Returns the swept item ids.
     */
    fun sweepOrphans(
        partDir: File,
        activeItemIds: Set<String>,
        now: Long = System.currentTimeMillis(),
        retentionMs: Long = 24L * 60L * 60L * 1000L
    ): List<String> {
        if (!partDir.isDirectory) return emptyList()
        val swept = mutableSetOf<String>()
        val candidates = partDir.listFiles()?.filter { file ->
            (file.name.endsWith(PART_SUFFIX) || file.name.endsWith(META_SUFFIX)) &&
                !file.name.endsWith("$META_SUFFIX.tmp")
        } ?: return emptyList()
        val ids = candidates.mapNotNull { file ->
            when {
                file.name.endsWith(PART_SUFFIX) -> file.name.removeSuffix(PART_SUFFIX)
                file.name.endsWith(META_SUFFIX) -> file.name.removeSuffix(META_SUFFIX)
                else -> null
            }
        }.toSet()
        ids.forEach { id ->
            if (id in activeItemIds) return@forEach
            val part = partFile(partDir, id)
            val meta = metaFile(partDir, id)
            val metaValid = readMeta(partDir, id) != null
            val newest = maxOf(
                if (part.exists()) part.lastModified() else 0L,
                if (meta.exists()) meta.lastModified() else 0L
            )
            val stale = retentionMs <= 0L || now - newest >= retentionMs
            if (!metaValid || stale) {
                deletePartAndMeta(partDir, id)
                swept.add(id)
            }
        }
        return swept.toList()
    }
}

/**
 * Keyed registry for concurrent transfers. A key identifies one logical transfer;
 * cancellation is per key and never touches siblings.
 */
class TransferRegistry<T : Any> {
    private val map = ConcurrentHashMap<String, T>()

    fun register(key: String, transfer: T): T? = map.put(key, transfer)

    fun get(key: String): T? = map[key]

    fun contains(key: String): Boolean = map.containsKey(key)

    fun remove(key: String, transfer: T): Boolean = map.remove(key, transfer)

    fun remove(key: String): T? = map.remove(key)

    fun cancel(key: String, onCancel: (T) -> Unit): Boolean {
        val transfer = map[key] ?: return false
        onCancel(transfer)
        return true
    }

    /** Cancels every registered transfer; returns the number cancelled. */
    fun cancelAll(onCancel: (T) -> Unit): Int {
        val snapshot = map.values.toList()
        snapshot.forEach { onCancel(it) }
        return snapshot.size
    }

    fun snapshot(): List<T> = map.values.toList()

    fun primary(): T? = map.values.firstOrNull()

    fun isEmpty(): Boolean = map.isEmpty()

    fun size(): Int = map.size

    fun clear() = map.clear()
}

/** Prompt TTL policy shared by the phone prompt coordinator and PC polling. */
object PromptTtl {
    const val PENDING_TTL_MS = 60_000L
    const val DECISION_TTL_MS = 5 * 60_000L

    fun isExpired(state: String, atMillis: Long, now: Long): Boolean = when (state) {
        "pending" -> now - atMillis >= PENDING_TTL_MS
        "download", "stream", "decline" -> now - atMillis >= DECISION_TTL_MS
        else -> true
    }
}
