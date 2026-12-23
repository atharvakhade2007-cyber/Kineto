package com.example.kineto.nearby

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class NearbyFileStoreCopyStreamTest {

    @Test
    fun shortStreamIsRejectedWhenExpectedSizeIsLarger() {
        val output = ByteArrayOutputStream()
        val outcome = NearbyFileStore.copyStream(
            ByteArrayInputStream("abc".toByteArray()),
            output,
            hash = false,
            expectedSize = 5L
        )

        assertFalse(outcome.ok)
        assertEquals(3L, outcome.bytes)
        assertNull(outcome.sha)
        assertArrayEquals("abc".toByteArray(), output.toByteArray())
    }

    @Test
    fun longStreamIsRejectedWhenExpectedSizeIsSmaller() {
        val output = ByteArrayOutputStream()
        val outcome = NearbyFileStore.copyStream(
            ByteArrayInputStream("abcdef".toByteArray()),
            output,
            hash = false,
            expectedSize = 4L
        )

        assertFalse(outcome.ok)
        assertEquals(6L, outcome.bytes)
        assertNull(outcome.sha)
    }

    @Test
    fun exactStreamIsAcceptedAndHashed() {
        val output = ByteArrayOutputStream()
        val outcome = NearbyFileStore.copyStream(
            ByteArrayInputStream("abc".toByteArray()),
            output,
            hash = true,
            expectedSize = 3L
        )

        assertTrue(outcome.ok)
        assertEquals(3L, outcome.bytes)
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            outcome.sha
        )
        assertArrayEquals("abc".toByteArray(), output.toByteArray())
    }
}
