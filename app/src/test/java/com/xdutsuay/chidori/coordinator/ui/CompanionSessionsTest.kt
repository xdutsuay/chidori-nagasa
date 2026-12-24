package com.xdutsuay.chidori.coordinator.ui

import com.xdutsuay.chidori.coordinator.model.CoordinatorStatus
import com.xdutsuay.chidori.coordinator.model.InstanceId
import com.xdutsuay.chidori.coordinator.model.PairedInstance
import com.xdutsuay.chidori.coordinator.model.PairingState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M6 coverage: the monitor session registry (cap, visibility, scoped close,
 * surface leases) and the per-session state isolation that replaces the old
 * single monitored-instance fields.
 */
class CompanionSessionsTest {

    private fun desktop(id: String, name: String = id) = PairedInstance(
        instanceId = InstanceId(id),
        displayName = name,
        lastKnownHost = "192.168.1.10",
        lastKnownPort = 8027,
        pairingState = PairingState.PAIRED,
    )

    @Test
    fun `at most three sessions - a fourth open is refused without evicting`() {
        val sessions = CompanionSessions()
        sessions.open(desktop("a"))
        sessions.open(desktop("b"))
        sessions.open(desktop("c"))

        assertNull(sessions.open(desktop("d")))

        assertEquals(listOf("a", "b", "c"), sessions.sessions.value.map { it.instanceId })
        assertFalse(sessions.hasCapacity())
    }

    @Test
    fun `opening an existing session reuses it and makes it visible`() {
        val sessions = CompanionSessions()
        val a = sessions.open(desktop("a"))!!
        sessions.open(desktop("b"))

        val reopened = sessions.open(desktop("a", name = "Renamed"))

        assertSame(a, reopened)
        assertEquals("a", sessions.visibleSessionId.value)
        assertEquals("Renamed", reopened!!.instance.displayName)
        assertEquals(2, sessions.sessions.value.size)
    }

    @Test
    fun `visible session polls at 3 s and hidden sessions at 15 s`() {
        val sessions = CompanionSessions()
        sessions.open(desktop("a"))
        sessions.open(desktop("b"))

        assertEquals(MONITOR_HIDDEN_INTERVAL_MILLIS, sessions.pollIntervalMillis("a"))
        assertEquals(MONITOR_VISIBLE_INTERVAL_MILLIS, sessions.pollIntervalMillis("b"))

        sessions.select("a")

        assertEquals(MONITOR_VISIBLE_INTERVAL_MILLIS, sessions.pollIntervalMillis("a"))
        assertEquals(MONITOR_HIDDEN_INTERVAL_MILLIS, sessions.pollIntervalMillis("b"))
    }

    @Test
    fun `closing one session leaves the others and promotes the next visible`() {
        val sessions = CompanionSessions()
        sessions.open(desktop("a"))
        sessions.open(desktop("b"))
        sessions.open(desktop("c"))

        val closed = sessions.close("c")

        assertEquals("c", closed?.instanceId)
        assertEquals(listOf("a", "b"), sessions.sessions.value.map { it.instanceId })
        assertEquals("b", sessions.visibleSessionId.value)
        assertNull(sessions.sessionFor("c"))
    }

    @Test
    fun `closing a hidden session does not change the visible one`() {
        val sessions = CompanionSessions()
        sessions.open(desktop("a"))
        sessions.open(desktop("b"))

        sessions.close("a")

        assertEquals("b", sessions.visibleSessionId.value)
        assertEquals(listOf("b"), sessions.sessions.value.map { it.instanceId })
    }

    @Test
    fun `a session stays pollable until the last surface lease is released`() {
        val sessions = CompanionSessions()
        sessions.open(desktop("a"))

        assertTrue(sessions.acquire("a"))
        assertTrue(sessions.acquire("a")) // e.g. phone fragment + tablet pane
        assertTrue(sessions.isHeld("a"))

        assertFalse(sessions.release("a")) // one surface still holds it
        assertTrue(sessions.isHeld("a"))

        assertTrue(sessions.release("a")) // last surface
        assertFalse(sessions.isHeld("a"))
    }

    @Test
    fun `leasing a session that is not open is refused and closing drops its lease`() {
        val sessions = CompanionSessions()
        assertFalse(sessions.acquire("missing"))
        sessions.open(desktop("a"))
        sessions.acquire("a")

        sessions.close("a")

        assertFalse(sessions.isHeld("a"))
        assertFalse(sessions.release("a"))
    }

    @Test
    fun `sync drops unpaired sessions only`() {
        val sessions = CompanionSessions()
        sessions.open(desktop("a"))
        sessions.open(desktop("b", name = "Old name"))

        sessions.sync(listOf(desktop("b", name = "New name"), desktop("c")))

        assertEquals(listOf("b"), sessions.sessions.value.map { it.instanceId })
        assertEquals("New name", sessions.sessionFor("b")!!.instance.displayName)
        assertEquals("b", sessions.visibleSessionId.value)
    }

    @Test
    fun `failure in one session never flips another's state`() {
        val sessions = CompanionSessions()
        val a = sessions.open(desktop("a"))!!
        val b = sessions.open(desktop("b"))!!

        repeat(2) {
            a.recordFailure()
            a.backoff.nextDelayMillis()
        }
        a.stale.value = true
        a.authLost.value = true
        a.status.value = CoordinatorStatus.DISCONNECTED
        a.notifySince = 42L
        b.backoff.nextDelayMillis()

        assertEquals(2, a.consecutiveFailures)
        assertEquals(0, b.consecutiveFailures)
        assertEquals(2, a.backoff.attempt)
        assertEquals(1, b.backoff.attempt)
        assertTrue(a.stale.value)
        assertFalse(b.stale.value)
        assertTrue(a.authLost.value)
        assertFalse(b.authLost.value)
        assertEquals(CoordinatorStatus.DISCONNECTED, a.status.value)
        assertNull(b.status.value)
        assertEquals(42L, a.notifySince)
        assertEquals(0L, b.notifySince)
    }

    @Test
    fun `resetting one session's failures leaves another's backoff alone`() {
        val sessions = CompanionSessions()
        val a = sessions.open(desktop("a"))!!
        val b = sessions.open(desktop("b"))!!
        a.recordFailure()
        a.backoff.nextDelayMillis()
        b.backoff.nextDelayMillis()

        a.resetFailures()

        assertEquals(0, a.consecutiveFailures)
        assertEquals(0, a.backoff.attempt)
        assertEquals(1, b.backoff.attempt)
    }
}
