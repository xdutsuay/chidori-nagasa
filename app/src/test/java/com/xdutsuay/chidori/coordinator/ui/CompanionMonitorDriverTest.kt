@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.xdutsuay.chidori.coordinator.ui

import com.xdutsuay.chidori.coordinator.FakeCoordinatorMonitorSource
import com.xdutsuay.chidori.coordinator.notifications.NeedsYouBadgeStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Process-owned monitor driver lifecycle (M6 hardening): loops run on the app
 * scope keyed by surface leases, survive short-lived ViewModel scopes, keep the
 * 3 s / 15 s cadence and per-session backoff, and obey the foreground gate.
 */
class CompanionMonitorDriverTest {

    private val a = FakeCoordinatorMonitorSource.desktop("a", "Studio")
    private val b = FakeCoordinatorMonitorSource.desktop("b", "Lab")

    @Before
    fun setUp() = NeedsYouBadgeStore.clear()

    @After
    fun tearDown() = NeedsYouBadgeStore.clear()

    @Test
    fun `driver polls from app scope even when a short-lived ViewModel scope is cancelled`() = runTest {
        val h = CompanionPollingHarness(listOf(a, b), testScheduler)
        try {
            h.driver.start()
            val viewModelScope = CoroutineScope(h.dispatcher)
            val session = h.sessions.open(a)!!
            h.sessions.acquire("a")
            // Old ViewModel code used to store monitorJob/notifyJob on itself;
            // the process driver owns its own jobs now.
            assertNull(session.monitorJob)
            tick()
            tick()

            viewModelScope.cancel()
            advanceTimeBy(MONITOR_VISIBLE_INTERVAL_MILLIS)
            tick()

            assertTrue(h.ownership.isMonitorOwned("a"))
            assertEquals(2, h.coordinator.statusByInstance["a"])
            assertTrue(h.coordinator.notificationsByInstanceId["a"]!!.isNotEmpty())
        } finally {
            h.close()
        }
    }

    @Test
    fun `visible session polls at 3 s and hidden session at 15 s`() = runTest {
        val h = CompanionPollingHarness(listOf(a, b), testScheduler)
        try {
            h.driver.start()
            h.sessions.open(a)
            h.sessions.acquire("a")
            h.sessions.open(b) // b is visible
            h.sessions.acquire("b")
            tick()
            tick()

            assertEquals(1, h.coordinator.statusByInstance["a"])
            assertEquals(1, h.coordinator.statusByInstance["b"])

            advanceTimeBy(MONITOR_VISIBLE_INTERVAL_MILLIS)
            tick()
            assertEquals(1, h.coordinator.statusByInstance["a"])
            assertEquals(2, h.coordinator.statusByInstance["b"])

            advanceTimeBy(MONITOR_HIDDEN_INTERVAL_MILLIS - MONITOR_VISIBLE_INTERVAL_MILLIS)
            tick()
            assertEquals(2, h.coordinator.statusByInstance["a"])
            assertEquals(6, h.coordinator.statusByInstance["b"])

            // Switching the visible chip wakes a into the 3 s cadence and
            // demotes b to 15 s.
            h.sessions.select("a")
            advanceTimeBy(MONITOR_VISIBLE_INTERVAL_MILLIS)
            tick()
            assertTrue((h.coordinator.statusByInstance["a"] ?: 0) >= 3)
            advanceTimeBy(MONITOR_HIDDEN_INTERVAL_MILLIS)
            tick()
            assertTrue((h.coordinator.statusByInstance["a"] ?: 0) >= 7)
            assertTrue((h.coordinator.statusByInstance["b"] ?: 0) <= 8)
        } finally {
            h.close()
        }
    }

    @Test
    fun `a failure backs off only its own session`() = runTest {
        val h = CompanionPollingHarness(listOf(a, b), testScheduler)
        try {
            h.driver.start()
            h.sessions.open(a)
            h.sessions.acquire("a")
            h.sessions.open(b)
            h.sessions.acquire("b")
            h.coordinator.statusFailsFor = setOf("a")
            h.coordinator.runsFailsFor = setOf("a")
            tick()
            tick()

            val aSession = h.sessions.sessionFor("a")!!
            val bSession = h.sessions.sessionFor("b")!!
            assertEquals(1, aSession.consecutiveFailures)
            assertEquals(0, bSession.consecutiveFailures)
            assertTrue(aSession.stale.value)
            assertFalse(bSession.stale.value)
            assertEquals(1, aSession.backoff.attempt)

            advanceTimeBy(3_000L)
            tick()
            assertEquals(0, bSession.backoff.attempt)
            assertEquals(2, h.coordinator.statusByInstance["b"])
            assertTrue(aSession.backoff.attempt >= 2)
        } finally {
            h.close()
        }
    }

    @Test
    fun `releasing the last lease stops only that session and releases its ownership`() = runTest {
        val h = CompanionPollingHarness(listOf(a, b), testScheduler)
        try {
            h.driver.start()
            h.sessions.open(a)
            h.sessions.open(b)
            h.sessions.acquire("a")
            h.sessions.acquire("b")
            h.sessions.acquire("b") // second surface holds b
            tick()
            tick()

            assertTrue(h.sessions.release("a"))
            assertFalse(h.sessions.isHeld("a"))
            tick()
            assertNull(h.ownership.ownerFor("a"))
            assertTrue(h.ownership.isMonitorOwned("b"))

            val before = h.coordinator.statusByInstance["b"]!!
            assertFalse(h.sessions.release("b"))
            advanceTimeBy(MONITOR_VISIBLE_INTERVAL_MILLIS)
            tick()
            assertEquals(before + 1, h.coordinator.statusByInstance["b"])
            assertTrue(h.ownership.isMonitorOwned("b"))

            assertTrue(h.sessions.release("b"))
            advanceTimeBy(MONITOR_VISIBLE_INTERVAL_MILLIS)
            tick()
            assertNull(h.ownership.ownerFor("b"))
        } finally {
            h.close()
        }
    }

    @Test
    fun `background stops loops and foreground resumes with the cursor preserved`() = runTest {
        val h = CompanionPollingHarness(listOf(a, b), testScheduler)
        try {
            h.driver.start()
            h.coordinator.notificationsByInstance["a"] = mutableListOf(
                h.page(h.event(42L, "run-1"), cursor = 42L),
            )
            h.sessions.open(a)
            h.sessions.acquire("a")
            tick()
            tick()
            assertEquals(42L, h.ownership.cursorFor("a"))
            assertEquals(1, h.posted.size)
            assertEquals("run-1", h.posted.first().second)

            h.updateForeground(false)
            advanceTimeBy(60_000L)
            tick()
            assertNull(h.ownership.ownerFor("a"))
            val stoppedAt = h.coordinator.statusByInstance["a"]!!
            val cursorBefore = h.ownership.cursorFor("a")

            h.updateForeground(true)
            tick()
            assertTrue(h.ownership.isMonitorOwned("a"))
            assertEquals(cursorBefore, h.ownership.cursorFor("a"))
            // The long-poll resumed from the shared cursor: no replay of event 42.
            assertEquals(1, h.posted.size)
            assertTrue(h.coordinator.statusByInstance["a"]!! > stoppedAt)
            assertEquals(0L, h.coordinator.notificationsByInstanceId["a"]!!.first().first)
            assertTrue(h.coordinator.notificationsByInstanceId["a"]!!.last().first >= 42L)
        } finally {
            h.close()
        }
    }

    @Test
    fun `auth lost on long poll parks that session without touching another`() = runTest {
        val h = CompanionPollingHarness(listOf(a, b), testScheduler)
        try {
            h.driver.start()
            h.coordinator.notificationsAuthLostFor = setOf("a")
            h.sessions.open(a)
            h.sessions.acquire("a")
            h.sessions.open(b)
            h.sessions.acquire("b")
            tick()
            tick()

            val aSession = h.sessions.sessionFor("a")!!
            assertTrue(aSession.authLost.value)
            assertTrue(aSession.stale.value)
            assertEquals(1, h.coordinator.markRequiresRepairCalls.get())
            assertFalse(h.sessions.sessionFor("b")!!.authLost.value)

            // Desktop revokes the failure: "Retry now" unparks both loops.
            h.coordinator.notificationsAuthLostFor = emptySet()
            h.driver.retry("a")
            tick()
            assertFalse(aSession.authLost.value)
            assertTrue(h.coordinator.notificationsByInstanceId["a"]!!.size >= 2)
        } finally {
            h.close()
        }
    }
}
