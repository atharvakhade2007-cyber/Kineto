package com.example.kineto.transfer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationRateGateTest {

    @Test
    fun emitsFirstUpdateImmediatelyAndRateLimitsTheNext() {
        val gate = NotificationRateGate<String>(300L)
        val first = gate.offer(1_000L, "start")
        assertEquals("start", first.emit)
        assertEquals(0L, first.waitMs)

        val second = gate.offer(1_050L, "progress-1")
        assertNull(second.emit)
        assertEquals(250L, second.waitMs)

        val early = gate.poll(1_299L)
        assertNull(early.emit)
        assertEquals(1L, early.waitMs)

        val due = gate.poll(1_300L)
        assertEquals("progress-1", due.emit)
        assertEquals(0L, due.waitMs)
        assertFalse(gate.hasPending())
    }

    @Test
    fun coalescesBurstToLatestState() {
        val gate = NotificationRateGate<String>(300L)
        assertEquals("begin", gate.offer(0L, "begin").emit)

        gate.offer(20L, "10%")
        gate.offer(60L, "20%")
        gate.offer(120L, "30%")
        val due = gate.poll(300L)

        assertEquals("30%", due.emit)
        assertFalse(gate.hasPending())
    }

    @Test
    fun terminalIsDeliveredBeforeLaterProgressQueuedBehindIt() {
        val gate = NotificationRateGate<String>(300L)
        assertEquals("progress", gate.offer(0L, "progress").emit)

        val terminal = gate.offer(50L, "terminal", protected = true)
        assertNull(terminal.emit)
        assertEquals(250L, terminal.waitMs)

        val later = gate.offer(80L, "next-transfer-progress")
        assertNull(later.emit)

        val firstDue = gate.poll(300L)
        assertEquals("terminal", firstDue.emit)
        assertEquals(300L, firstDue.waitMs)

        val nextDue = gate.poll(600L)
        assertEquals("next-transfer-progress", nextDue.emit)
        assertEquals(0L, nextDue.waitMs)
    }

    @Test
    fun terminalReplacesPendingProgressInTheSameWindow() {
        val gate = NotificationRateGate<String>(300L)
        assertEquals("progress", gate.offer(0L, "progress").emit)
        gate.offer(40L, "more-progress")
        gate.offer(80L, "terminal", protected = true)

        val due = gate.poll(300L)
        assertEquals("terminal", due.emit)
        assertFalse(gate.hasPending())
    }

    @Test
    fun consecutiveTerminalsAreBothDeliveredInOrder() {
        val gate = NotificationRateGate<String>(300L)
        assertEquals("progress", gate.offer(0L, "progress").emit)
        gate.offer(30L, "terminal-a", protected = true)
        gate.offer(60L, "terminal-b", protected = true)

        val first = gate.poll(300L)
        assertEquals("terminal-a", first.emit)
        assertEquals(300L, first.waitMs)

        val second = gate.poll(600L)
        assertEquals("terminal-b", second.emit)
        assertEquals(0L, second.waitMs)
        assertFalse(gate.hasPending())
    }

    @Test
    fun manyTerminalUpdatesAreAllDeliveredInOrder() {
        val gate = NotificationRateGate<Int>(300L)
        val emitted = ArrayList<Int>()
        var now = 0L
        repeat(20) { value ->
            val decision = gate.offer(now, value, protected = true)
            decision.emit?.let { emitted.add(it) }
            now += 10L
        }
        while (gate.hasPending()) {
            now += 300L
            val decision = gate.poll(now)
            decision.emit?.let { emitted.add(it) }
        }
        assertEquals((0 until 20).toList(), emitted)
    }

    @Test
    fun emitsImmediatelyAgainAfterWindowPassesAndReportsPending() {
        val gate = NotificationRateGate<String>(300L)
        assertEquals("a", gate.offer(0L, "a").emit)
        gate.offer(50L, "b")

        assertTrue(gate.hasPending())
        assertEquals("c", gate.offer(400L, "c").emit)
        // The new immediate state replaced the stale pending one.
        assertFalse(gate.hasPending())
        assertTrue(gate.poll(500L).idle)
    }
}
