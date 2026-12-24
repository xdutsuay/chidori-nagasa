@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.xdutsuay.chidori.coordinator.notifications

import com.xdutsuay.chidori.coordinator.FakeCoordinatorMonitorSource
import com.xdutsuay.chidori.coordinator.ui.CompanionPollingHarness
import com.xdutsuay.chidori.coordinator.ui.tick
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * Ownership claims and hand-off between the process monitor driver and the
 * badge poller (plan §4.2 rule 9 / §5.3 / §8 risk 1): no double `/notifications`
 * poll, no double badge writes, and no lost events when ownership transfers.
 */
class NeedsYouBadgePollerOwnershipTest {

    private val a = FakeCoordinatorMonitorSource.desktop("a", "Studio")
    private val b = FakeCoordinatorMonitorSource.desktop("b", "Lab")

    @Before
    fun setUp() = NeedsYouBadgeStore.clear()

    @After
    fun tearDown() = NeedsYouBadgeStore.clear()

    @Test
    fun `badge poller defers to a monitor-owned desktop and covers the rest`() = runTest {
        val h = CompanionPollingHarness(listOf(a, b), testScheduler)
        try {
            h.coordinator.listRunsByInstance["b"] = mutableListOf(
                listOf(FakeCoordinatorMonitorSource.run("b-run")),
            )
            h.driver.start()
            h.sessions.open(a)
            h.sessions.acquire("a")
            tick()
            tick() // monitor claims a before the badge poller starts
            val driverRuns = h.coordinator.listRunsByInstanceId["a"] ?: 0
            h.badgePoller.start()
            tick()

            assertEquals(NeedsYouOwner.MONITOR, h.ownership.ownerFor("a"))
            assertEquals(NeedsYouOwner.BADGE, h.ownership.ownerFor("b"))
            assertEquals(driverRuns, h.coordinator.listRunsByInstanceId["a"] ?: 0)
            assertEquals(1, h.coordinator.listRunsByInstanceId["b"] ?: 0)
            assertEquals(listOf(0L to 20_000L), h.coordinator.notificationsByInstanceId["a"])
            assertNull(h.coordinator.notificationsByInstanceId["b"])
            assertEquals(1, NeedsYouBadgeStore.countFor("b"))
            assertEquals(0, NeedsYouBadgeStore.countFor("a"))
        } finally {
            h.close()
        }
    }

    @Test
    fun `handoff from monitor to badge catches up once and back to monitor replays nothing`() = runTest {
        val h = CompanionPollingHarness(listOf(a), testScheduler)
        try {
            h.coordinator.notificationsByInstance["a"] = mutableListOf(
                h.page(h.event(1L, "old-run"), cursor = 1L),
                h.page(h.event(2L, "gap-run"), cursor = 2L),
            )
            h.coordinator.listRunsByInstance["a"] = mutableListOf(
                listOf(
                    FakeCoordinatorMonitorSource.run("r1"),
                    FakeCoordinatorMonitorSource.run("r2"),
                ),
            )
            h.driver.start()
            h.sessions.open(a)
            h.sessions.acquire("a")
            tick()
            tick() // monitor claims a and consumes the first event page
            val driverRuns = h.coordinator.listRunsByInstanceId["a"] ?: 0
            h.badgePoller.start()
            runCurrent()

            // Monitor alone owns /notifications for a (20 s long-poll).
            assertEquals(1L, h.ownership.cursorFor("a"))
            assertEquals(1, h.posted.size)
            assertEquals("old-run", h.posted.first().second)
            assertEquals(0L to 20_000L, h.coordinator.notificationsByInstanceId["a"]!!.first())
            assertEquals(driverRuns, h.coordinator.listRunsByInstanceId["a"] ?: 0)

            // Close monitor: badge claims a, catches up event 2 from cursor 1,
            // then sets the authoritative count from /runs.
            h.sessions.close("a")
            tick()
            tick()
            tick() // catch-up (40 ms) then authoritative /runs (1 ms)

            assertEquals(NeedsYouOwner.BADGE, h.ownership.ownerFor("a"))
            assertEquals(2L, h.ownership.cursorFor("a"))
            assertEquals(2, h.posted.size)
            assertEquals("gap-run", h.posted.last().second)
            // Long-poll (since=1, wait=20 s) was in flight when monitor closed;
            // the badge's hand-off catch-up uses since=1, wait=0.
            assertEquals(1L to 0L, h.coordinator.notificationsByInstanceId["a"]!!.last())
            // The badge poller took over /runs exactly once after the hand-off.
            assertEquals(driverRuns + 1, h.coordinator.listRunsByInstanceId["a"] ?: 0)
            assertEquals(2, NeedsYouBadgeStore.countFor("a"))

            // Reopen monitor: long-poll resumes at cursor 2 (no replay, no lost event).
            h.sessions.open(a)
            h.sessions.acquire("a")
            tick()
            tick()

            assertEquals(NeedsYouOwner.MONITOR, h.ownership.ownerFor("a"))
            assertEquals(2L, h.ownership.cursorFor("a"))
            assertEquals(2, h.posted.size)
            assertEquals(2L, h.coordinator.notificationsByInstanceId["a"]!!.last().first)
        } finally {
            h.close()
        }
    }

    @Test
    fun `stale in-flight badge write is discarded when monitor claims desktop`() = runTest {
        val h = CompanionPollingHarness(listOf(a), testScheduler)
        try {
            h.coordinator.listRunsByInstance["a"] = mutableListOf(
                listOf(
                    FakeCoordinatorMonitorSource.run("stale-1"),
                    FakeCoordinatorMonitorSource.run("stale-2"),
                ),
            )
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            h.coordinator.onListRuns = { id ->
                if (id.value == "a" && !entered.isCompleted) {
                    entered.complete(Unit)
                    release.await()
                }
            }
            h.badgePoller.start()
            tick()
            entered.await()

            // While the badge poller is in flight, the monitor opens and posts
            // the authoritative count (1) from its own /runs poll.
            h.coordinator.onListRuns = null
            h.coordinator.listRunsByInstance["a"] = mutableListOf(
                listOf(FakeCoordinatorMonitorSource.run("authoritative")),
            )
            h.sessions.open(a)
            h.sessions.acquire("a")
            h.driver.start()
            tick()
            assertEquals(1, NeedsYouBadgeStore.countFor("a"))

            release.complete(Unit)
            tick()

            assertEquals(1, NeedsYouBadgeStore.countFor("a"))
            assertEquals(2, h.coordinator.listRunsByInstanceId["a"])
        } finally {
            h.close()
        }
    }

    @Test
    fun `background stops badge polls and foreground resyncs without double dispatch`() = runTest {
        val h = CompanionPollingHarness(listOf(a), testScheduler)
        try {
            h.coordinator.notificationsByInstance["a"] = mutableListOf(
                h.page(h.event(5L, "before-background"), cursor = 5L),
                h.page(h.event(6L, "while-away"), cursor = 6L),
            )
            h.badgePoller.start()
            h.driver.start()
            h.sessions.open(a)
            h.sessions.acquire("a")
            tick()
            assertEquals(5L, h.ownership.cursorFor("a"))
            assertEquals(1, h.posted.size)

            // Monitor closes while event 6 arrives: badge catches it up once.
            h.sessions.close("a")
            tick()
            tick()
            assertEquals(6L, h.ownership.cursorFor("a"))
            assertEquals(2, h.posted.size)
            assertEquals("while-away", h.posted.last().second)
            assertEquals(NeedsYouOwner.BADGE, h.ownership.ownerFor("a"))

            h.updateForeground(false)
            tick()
            assertNull(h.ownership.ownerFor("a"))
            val pollsBefore = h.coordinator.listRunsByInstanceId["a"] ?: 0
            advanceTimeBy(60_000L)
            tick()
            assertEquals(pollsBefore, h.coordinator.listRunsByInstanceId["a"] ?: 0)

            h.updateForeground(true)
            h.now += 60_000L
            tick()
            tick()
            assertEquals(6L, h.ownership.cursorFor("a"))
            assertEquals(2, h.posted.size)
            assertEquals(NeedsYouOwner.BADGE, h.ownership.ownerFor("a"))
        } finally {
            h.close()
        }
    }
}
