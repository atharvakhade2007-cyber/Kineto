package com.example.kineto.network

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URL

class CleartextPolicyTest {

    @Test
    fun cleartextIsAllowedOnPrivateAndLoopbackAddresses() {
        listOf(
            "http://192.168.1.20:8080/api/files",
            "http://10.0.0.5:8080/",
            "http://172.16.0.1/",
            "http://172.31.255.254/",
            "http://127.0.0.1:8080/stream/1",
            "http://169.254.10.20/",
            "http://localhost:8080/",
            "http://phone.local:8080/",
            "http://[::1]:8080/"
        ).forEach { url ->
            assertTrue("$url must be allowed", CleartextPolicy.allows(URL(url)))
        }
    }

    @Test
    fun cleartextToPublicAddressesIsBlocked() {
        listOf(
            "http://example.com/",
            "http://8.8.8.8/",
            "http://172.15.0.1/",
            "http://172.32.0.1/",
            "http://192.169.1.1/",
            "http://203.0.113.10:8080/"
        ).forEach { url ->
            assertFalse("$url must be blocked", CleartextPolicy.allows(URL(url)))
        }
    }

    @Test
    fun httpsIsAllowedForAnyHost() {
        assertTrue(CleartextPolicy.allows(URL("https://example.com/")))
        assertTrue(CleartextPolicy.allows(URL("https://192.168.1.20:8443/")))
    }

    @Test
    fun malformedUrlsAreBlocked() {
        assertFalse(CleartextPolicy.allows("not a url"))
    }
}
