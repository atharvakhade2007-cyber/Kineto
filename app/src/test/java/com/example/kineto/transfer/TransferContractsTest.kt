package com.example.kineto.transfer

import com.example.kineto.service.ServerAuth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class TransferContractsTest {

    @Test
    fun duplicateNamingIndexesAndFindsFirstFreeName() {
        assertEquals("report (2).pdf", DuplicateNaming.indexed("report.pdf", 2))
        assertEquals("notes (1)", DuplicateNaming.indexed("notes", 1))
        assertEquals("a.b (1).txt", DuplicateNaming.indexed("a.b.txt", 1))
        assertEquals("report.pdf", DuplicateNaming.uniqueName("report.pdf", emptySet()))
        assertEquals(
            "report (2).pdf",
            DuplicateNaming.uniqueName("report.pdf", setOf("report.pdf", "report (1).pdf"))
        )
    }

    @Test
    fun duplicateApkReuploadResolvesToUniqueName() {
        val existingApk = setOf("app-debug.apk")
        assertEquals("app-debug.apk", DuplicateNaming.uniqueName("app-debug.apk", emptySet()))
        assertEquals("app-debug (1).apk", DuplicateNaming.uniqueName("app-debug.apk", existingApk))
        assertEquals(
            "app-debug (2).apk",
            DuplicateNaming.uniqueName(
                "app-debug.apk",
                existingApk + "app-debug (1).apk"
            )
        )
        // The indexed suffix keeps the extension in place for uppercase APK names too.
        assertEquals("APP-DEBUG (1).APK", DuplicateNaming.indexed("APP-DEBUG.APK", 1))
    }

    @Test
    fun duplicatePromptFallsBackToAutoRenameAfterTtl() {
        val registry = DuplicatePromptRegistry(ttlMs = 15_000L)
        val prompt = registry.ask("clip.mp4", now = 1_000L, id = "p1")
        assertEquals(16_000L, prompt.expiresAt)

        assertNull(registry.choiceOf("p1", now = 15_999L))
        assertEquals(DuplicateChoice.AUTO_RENAME, registry.choiceOf("p1", now = 16_000L))
        assertFalse(registry.resolve("p1", DuplicateChoice.OVERWRITE, now = 16_100L))
        assertEquals(null, registry.pendingPrompt(now = 16_100L))
    }

    @Test
    fun duplicatePromptAcceptsExplicitChoiceOnce() {
        val registry = DuplicatePromptRegistry()
        val prompt = registry.ask("photo.jpg", now = 5_000L, id = "p2")
        assertTrue(registry.resolve(prompt.id, DuplicateChoice.SKIP, now = 6_000L))
        assertEquals(DuplicateChoice.SKIP, registry.choiceOf(prompt.id, now = 7_000L))
        assertFalse(registry.resolve(prompt.id, DuplicateChoice.OVERWRITE, now = 7_500L))
        assertNull(registry.choiceOf("missing", now = 7_500L))
    }

    @Test
    fun expireSweepsTimedOutAndOldSettledPrompts() {
        val registry = DuplicatePromptRegistry(ttlMs = 1_000L)
        registry.ask("one.bin", now = 0L, id = "a")
        registry.ask("two.bin", now = 0L, id = "b")
        registry.resolve("b", DuplicateChoice.OVERWRITE, now = 10L)

        assertEquals(1, registry.expire(now = 1_000L))
        assertEquals(DuplicateChoice.AUTO_RENAME, registry.choiceOf("a", now = 1_000L))
        // After four TTLs settled records are dropped; the effective decision was taken.
        assertNotNull(registry.choiceOf("b", now = 1_000L))
        registry.expire(now = 5_000L)
        assertNull(registry.choiceOf("b", now = 5_000L))
    }

    @Test
    fun videoRulesCoverMimeAndExtensions() {
        assertTrue(VideoRules.isVideoLike("holiday.mp4", ""))
        assertTrue(VideoRules.isVideoLike("clip.MKV", "application/octet-stream"))
        assertTrue(VideoRules.isVideoLike("noext", "video/quicktime"))
        assertFalse(VideoRules.isVideoLike("photo.jpg", "image/jpeg"))
        assertFalse(VideoRules.isVideoLike("archive.zip", ""))
    }

    @Test
    fun rangeClassificationDistinguishesPartialAndWholeDownloads() {
        assertTrue(TransferRanges.isWholeFile(null, 1_000L))
        assertTrue(TransferRanges.isWholeFile(0L to 999L, 1_000L))
        assertFalse(TransferRanges.isWholeFile(0L to 99L, 1_000L))
        assertFalse(TransferRanges.isWholeFile(500L to 999L, 1_000L))

        assertTrue(TransferRanges.isCompletedWhole(true, 1_000L, 1_000L))
        assertFalse(TransferRanges.isCompletedWhole(true, 1_000L, 999L))
        assertFalse(TransferRanges.isCompletedWhole(false, 1_000L, 1_000L))
        assertTrue(TransferRanges.isCompletedWhole(true, 0L, 10L))
    }

    @Test
    fun transferPhaseMapsStatusesWithoutPromotingPartialProgress() {
        assertEquals(TransferPhase.RECEIVING, TransferPhase.of("RECEIVING"))
        assertEquals(TransferPhase.RECEIVING, TransferPhase.of("DOWNLOADING"))
        assertEquals(TransferPhase.SAVING, TransferPhase.of("SAVING"))
        assertEquals(TransferPhase.COMMITTING, TransferPhase.of("COMMITTING"))
        assertNull(TransferPhase.of("COMPLETED"))
        assertTrue(TransferPhase.isActiveStatus("SAVING"))
        assertTrue(TransferPhase.isActiveStatus("COMMITTING"))
        assertFalse(TransferPhase.isActiveStatus("FAILED"))
        assertFalse(TransferPhase.isActiveStatus("COMPLETED"))
    }

    @Test
    fun promptTtlDistinguishesPendingAndSettledStates() {
        assertFalse(PromptTtl.isExpired("pending", atMillis = 0L, now = 59_999L))
        assertTrue(PromptTtl.isExpired("pending", atMillis = 0L, now = 60_000L))
        assertFalse(PromptTtl.isExpired("download", atMillis = 0L, now = 299_999L))
        assertTrue(PromptTtl.isExpired("download", atMillis = 0L, now = 300_000L))
        assertFalse(PromptTtl.isExpired("decline", atMillis = 0L, now = 100_000L))
        assertTrue(PromptTtl.isExpired("unknown", atMillis = 0L, now = 0L))
    }

    @Test
    fun uploadKeyDistinguishesSameNameAndSizeSelectionsByContentIdentity() {
        val first = UploadParts.uploadKey("pc-1", "clip.mp4", 4_096L, 100L, "fingerprint-a")
        val reselected = UploadParts.uploadKey("pc-1", "clip.mp4", 4_096L, 100L, "fingerprint-a")
        val sameSizeDifferentContent = UploadParts.uploadKey("pc-1", "clip.mp4", 4_096L, 100L, "fingerprint-b")
        val otherClient = UploadParts.uploadKey("pc-2", "clip.mp4", 4_096L, 100L, "fingerprint-a")

        assertEquals(first, reselected)
        assertNotEquals(first, sameSizeDifferentContent)
        assertNotEquals(first, otherClient)
        assertEquals(UploadParts.itemIdFor(first), UploadParts.itemIdFor(reselected))
        assertNotEquals(UploadParts.itemIdFor(first), UploadParts.itemIdFor(sameSizeDifferentContent))
    }

    @Test
    fun sidecarRoundTripValidatesIdentityAndDeletesCleanly() {
        val dir = Files.createTempDirectory("kineto-parts").toFile()
        try {
            val itemId = UploadParts.itemIdFor("key-1")
            UploadParts.partFile(dir, itemId).writeBytes(ByteArray(10) { it.toByte() })
            assertTrue(
                UploadParts.writeMeta(
                    dir,
                    itemId,
                    UploadPartMeta("key-1", "video.mp4", 10L, 1234L)
                )
            )
            val meta = UploadParts.readMeta(dir, itemId)
            assertNotNull(meta)
            assertTrue(UploadParts.validate(meta, "key-1", "video.mp4", 10L))
            assertFalse(UploadParts.validate(meta, "other-key", "video.mp4", 10L))
            assertFalse(UploadParts.validate(meta, "key-1", "video.mp4", 11L))
            assertFalse(UploadParts.validate(meta, "key-1", "other.mp4", 10L))
            assertFalse(UploadParts.validate(meta, "key-1", "video.mp4", 0L))
            assertFalse(UploadParts.validate(null, "key-1", "video.mp4", 10L))

            assertTrue(UploadParts.deletePartAndMeta(dir, itemId))
            assertFalse(UploadParts.partFile(dir, itemId).exists())
            assertFalse(UploadParts.metaFile(dir, itemId).exists())
            assertNull(UploadParts.readMeta(dir, itemId))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun orphanSweepKeepsActiveFreshAndRemovesInvalidOrStaleParts() {
        val dir = Files.createTempDirectory("kineto-sweep").toFile()
        try {
            val now = 200_000_000L
            // Active upload must survive regardless of age.
            val activeId = UploadParts.itemIdFor("active")
            UploadParts.partFile(dir, activeId).writeBytes(byteArrayOf(1, 2, 3))
            UploadParts.writeMeta(dir, activeId, UploadPartMeta("active", "a.bin", 3L, 0L))

            // Fresh orphan with valid metadata is retained until retention elapses.
            val freshId = UploadParts.itemIdFor("fresh")
            UploadParts.partFile(dir, freshId).writeBytes(byteArrayOf(4))
            UploadParts.writeMeta(dir, freshId, UploadPartMeta("fresh", "b.bin", 1L, now))
            assertTrue(UploadParts.partFile(dir, freshId).setLastModified(now))
            assertTrue(UploadParts.metaFile(dir, freshId).setLastModified(now))

            // Invalid metadata orphan is swept immediately.
            val invalidId = UploadParts.itemIdFor("invalid")
            UploadParts.partFile(dir, invalidId).writeBytes(byteArrayOf(5))
            UploadParts.metaFile(dir, invalidId).writeText("not-a-sidecar")

            // Valid metadata but stale beyond retention is swept.
            val staleId = UploadParts.itemIdFor("stale")
            UploadParts.partFile(dir, staleId).writeBytes(byteArrayOf(6))
            UploadParts.writeMeta(dir, staleId, UploadPartMeta("stale", "c.bin", 1L, 0L))
            val old = now - 48L * 60L * 60L * 1000L
            assertTrue(UploadParts.partFile(dir, staleId).setLastModified(old))
            assertTrue(UploadParts.metaFile(dir, staleId).setLastModified(old))

            // A stray sidecar without its part is also orphaned.
            val metaOnlyId = UploadParts.itemIdFor("meta-only")
            UploadParts.writeMeta(dir, metaOnlyId, UploadPartMeta("meta-only", "d.bin", 1L, 0L))
            assertTrue(UploadParts.metaFile(dir, metaOnlyId).setLastModified(old))

            val swept = UploadParts.sweepOrphans(dir, setOf(activeId), now = now).toSet()
            assertEquals(setOf(invalidId, staleId, metaOnlyId), swept)
            assertTrue(UploadParts.partFile(dir, activeId).exists())
            assertTrue(UploadParts.metaFile(dir, activeId).exists())
            assertTrue(UploadParts.partFile(dir, freshId).exists())
            assertFalse(UploadParts.partFile(dir, invalidId).exists())
            assertFalse(UploadParts.partFile(dir, staleId).exists())
            assertFalse(UploadParts.metaFile(dir, metaOnlyId).exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun transferRegistryCancelsOnlyTheRequestedKey() {
        val registry = TransferRegistry<String>()
        registry.register("upload-a", "transfer-a")
        registry.register("upload-b", "transfer-b")

        val cancelled = mutableListOf<String>()
        assertTrue(registry.cancel("upload-a") { cancelled.add(it) })
        assertFalse(registry.cancel("missing") { cancelled.add(it) })
        assertEquals(listOf("transfer-a"), cancelled)
        assertTrue(registry.contains("upload-a"))
        assertTrue(registry.contains("upload-b"))

        assertTrue(registry.remove("upload-a", "transfer-a"))
        assertFalse(registry.remove("upload-a", "transfer-a"))
        assertEquals(1, registry.size())
        assertTrue(registry.remove("upload-b", "transfer-b"))
        assertTrue(registry.isEmpty())
    }

    @Test
    fun lockCancelsAllInFlightUploadsAndLateCallbacksDoNotResurrectState() {
        val registry = TransferRegistry<String>()
        registry.register("upload-1", "one")
        registry.register("upload-2", "two")

        val cancelled = mutableListOf<String>()
        assertEquals(2, registry.cancelAll { cancelled.add(it) })
        assertEquals(setOf("one", "two"), cancelled.toSet())
        // A callback that finishes after lock must fail to remove/replace a new transfer.
        registry.register("upload-1", "new-one")
        assertFalse(registry.remove("upload-1", "one"))
        assertEquals("new-one", registry.get("upload-1"))
    }

    @Test
    fun concurrentUploadsAreTrackedPerKeyAndAllCancelledTogether() {
        val registry = TransferRegistry<Int>()
        val threads = 4
        val start = CountDownLatch(1)
        val done = CountDownLatch(threads)
        val pool = Executors.newFixedThreadPool(threads)
        try {
            repeat(threads) { index ->
                pool.submit {
                    start.await()
                    registry.register("upload-$index", index)
                    done.countDown()
                }
            }
            start.countDown()
            assertTrue(done.await(5, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }
        assertEquals(threads, registry.size())
        val cancelled = mutableSetOf<Int>()
        assertEquals(threads, registry.cancelAll { synchronized(cancelled) { cancelled.add(it) } })
        assertEquals((0 until threads).toSet(), cancelled)
    }

    @Test
    fun authTokenPrecedencePrefersHeaderThenCookieThenQuery() {
        assertEquals("header-token", ServerAuth.pickToken(" header-token ", "cookie-token", "query-token"))
        assertEquals("cookie-token", ServerAuth.pickToken("  ", "cookie-token", "query-token"))
        assertEquals("cookie-token", ServerAuth.pickToken(null, "cookie-token", "query-token"))
        assertEquals("query-token", ServerAuth.pickToken(null, null, "query-token"))
        assertEquals("", ServerAuth.pickToken("", "", ""))
        assertEquals("", ServerAuth.pickToken(null, null, null))
    }
}
