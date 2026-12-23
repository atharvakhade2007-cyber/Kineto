package com.example.kineto.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TlsRelayHeadersTest {

    @Test
    fun clientForwardingHeadersAreStrippedAndReplaced() {
        val raw = "POST /api/upload HTTP/1.1\r\n" +
            "Host: phone:8443\r\n" +
            "X-Forwarded-Proto: http\r\n" +
            "X-Forwarded-For: 6.6.6.6\r\n" +
            "x-forwarded-for: 7.7.7.7\r\n" +
            "Content-Length: 12\r\n\r\n"

        val head = rewriteRelayRequestHead(raw, "192.168.1.50")

        assertNotNull(head)
        head!!
        assertEquals("POST", head.method)
        assertEquals(12L, head.contentLength)
        assertFalse(head.chunked)
        assertTrue(head.text.contains("X-Forwarded-Proto: https\r\n"))
        assertTrue(head.text.contains("X-Forwarded-For: 192.168.1.50\r\n"))
        assertFalse(head.text.contains("6.6.6.6"))
        assertFalse(head.text.contains("7.7.7.7"))
        assertFalse(head.text.contains("X-Forwarded-Proto: http\r\n"))
        assertEquals(1, Regex("X-Forwarded-Proto:", RegexOption.IGNORE_CASE).findAll(head.text).count())
        assertEquals(1, Regex("X-Forwarded-For:", RegexOption.IGNORE_CASE).findAll(head.text).count())
        assertTrue(head.text.endsWith("\r\n\r\n"))
    }

    @Test
    fun chunkedRequestKeepsChunkedAndGetsTrustedHeaders() {
        val raw = "POST /api/event HTTP/1.1\r\n" +
            "Host: phone:8443\r\n" +
            "Transfer-Encoding: chunked\r\n" +
            "X-Forwarded-Proto: https\r\n\r\n"

        val head = rewriteRelayRequestHead(raw, "10.0.0.8")

        assertNotNull(head)
        head!!
        assertTrue(head.chunked)
        assertEquals(-1L, head.contentLength)
        assertTrue(head.text.contains("Transfer-Encoding: chunked\r\n"))
        assertTrue(head.text.contains("X-Forwarded-For: 10.0.0.8\r\n"))
    }

    @Test
    fun missingClientIpAddsNoForwardedForAndInvalidHeadIsRejected() {
        val get = rewriteRelayRequestHead(
            "GET /api/files HTTP/1.1\r\nHost: phone:8443\r\n\r\n",
            ""
        )
        assertNotNull(get)
        assertFalse(get!!.text.contains("X-Forwarded-For:"))
        assertTrue(get.text.contains("X-Forwarded-Proto: https\r\n"))

        assertNull(rewriteRelayRequestHead("not http at all\r\n\r\n", "10.0.0.1"))
    }
}
