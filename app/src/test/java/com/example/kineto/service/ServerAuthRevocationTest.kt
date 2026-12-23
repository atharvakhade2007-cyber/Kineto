package com.example.kineto.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap

class ServerAuthRevocationTest {

    private fun session(hash: String, clientId: String, mode: String) = ServerAuth.Session(
        tokenHash = hash,
        clientId = clientId,
        clientName = "PC",
        mode = mode,
        createdAt = 0L,
        expiresAt = Long.MAX_VALUE
    )

    @Test
    fun revokingOneDeviceDropsOnlyItsSessions() {
        val sessions = ConcurrentHashMap<String, ServerAuth.Session>().apply {
            put("hash-a", session("hash-a", "pc-one", ServerAuth.MODE_TRUSTED))
            put("hash-b", session("hash-b", "pc-one", ServerAuth.MODE_PIN))
            put("hash-c", session("hash-c", "pc-two", ServerAuth.MODE_TRUSTED))
            put("hash-d", session("hash-d", "pc-two", ServerAuth.MODE_GUEST))
        }

        val removed = ServerAuth.removeSessionsForClient(sessions, " pc-one ")

        assertEquals(2, removed)
        assertEquals(setOf("hash-c", "hash-d"), sessions.keys)
        assertEquals(0, ServerAuth.removeSessionsForClient(sessions, " "))
        assertEquals(0, ServerAuth.removeSessionsForClient(sessions, "missing"))
    }

    @Test
    fun trustedSessionIsRejectedWhenItsStoredTokenIsGone() {
        val trusted = session("hash-a", "pc-one", ServerAuth.MODE_TRUSTED)
        assertTrue(ServerAuth.isTrustedTokenStillStored(trusted, setOf("hash-a")))
        assertFalse(ServerAuth.isTrustedTokenStillStored(trusted, emptySet()))
        assertFalse(ServerAuth.isTrustedTokenStillStored(trusted, setOf("other")))
    }

    @Test
    fun shortLivedSessionsDoNotNeedStoredTokens() {
        assertTrue(
            ServerAuth.isTrustedTokenStillStored(
                session("hash-b", "pc-one", ServerAuth.MODE_PIN),
                emptySet()
            )
        )
        assertTrue(
            ServerAuth.isTrustedTokenStillStored(
                session("hash-c", "pc-two", ServerAuth.MODE_GUEST),
                emptySet()
            )
        )
    }
}
