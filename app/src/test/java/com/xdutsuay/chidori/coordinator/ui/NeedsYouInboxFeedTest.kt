@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.xdutsuay.chidori.coordinator.ui

import com.xdutsuay.chidori.coordinator.FakeCoordinatorMonitorSource
import com.xdutsuay.chidori.coordinator.model.AgentRunState
import com.xdutsuay.chidori.coordinator.notifications.NeedsYouBadgeStore
import com.xdutsuay.chidori.coordinator.notifications.NeedsYouOwner
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Inbox defers to a monitor-owned desktop's runs/cursor (plan §4.2 rule 9, §5.3). */
class NeedsYouInboxFeedTest {

    private val a = FakeCoordinatorMonitorSource.desktop("a", "Studio")
    private val b = FakeCoordinatorMonitorSource.desktop("b", "Lab")

    @Before
    fun setUp() = NeedsYouBadgeStore.clear()

    @After
    fun tearDown() = NeedsYouBadgeStore.clear()

    @Test
    fun `inbox reads monitor-owned runs instead of polling that desktop`() = runTest {
        val h = CompanionPollingHarness(listOf(a, b), testScheduler)
        try {
            h.coordinator.listRunsByInstance["a"] = mutableListOf(
                listOf(FakeCoordinatorMonitorSource.run("a-needs-you")),
            )
            h.coordinator.listRunsByInstance["b"] = mutableListOf(
                listOf(FakeCoordinatorMonitorSource.run("b-needs-you")),
            )
            val feed = NeedsYouInboxFeed(h.coordinator, h.ownership, h.sessions)
            h.driver.start()
            h.sessions.open(a)
            h.sessions.acquire("a")
            tick()
            tick()
            val driverPolls = h.coordinator.listRunsByInstanceId["a"] ?: 0
            h.badgePoller.start()
            tick()

            // The driver's poll populated a's session runs; neither the badge
            // poller nor the inbox may add /runs calls for a.
            assertEquals(driverPolls, h.coordinator.listRunsByInstanceId["a"] ?: 0)
            assertEquals(NeedsYouOwner.MONITOR, h.ownership.ownerFor("a"))

            val badgeRunsB = h.coordinator.listRunsByInstanceId["b"] ?: 0
            feed.onPairedChanged(listOf(a, b))
            feed.refresh()

            assertEquals(driverPolls, h.coordinator.listRunsByInstanceId["a"] ?: 0)
            // The inbox polls b (badge-owned) for its run summaries once.
            assertEquals(badgeRunsB + 1, h.coordinator.listRunsByInstanceId["b"] ?: 0)
            val ids = feed.items.value.map { it.run.runId }.toSet()
            assertEquals(setOf("a-needs-you", "b-needs-you"), ids)
            assertTrue(feed.staleInstanceIds.value.isEmpty())
        } finally {
            h.close()
        }
    }

    @Test
    fun `ownership release makes inbox poll the desktop again`() = runTest {
        val h = CompanionPollingHarness(listOf(a), testScheduler)
        try {
            h.coordinator.listRunsByInstance["a"] = mutableListOf(
                listOf(
                    FakeCoordinatorMonitorSource.run("a-run-1"),
                    FakeCoordinatorMonitorSource.run("a-run-2", AgentRunState.COMPLETED),
                ),
            )
            val feed = NeedsYouInboxFeed(h.coordinator, h.ownership, h.sessions)
            h.sessions.open(a)
            h.sessions.acquire("a")
            h.driver.start()
            tick()
            val driverPolls = h.coordinator.listRunsByInstanceId["a"] ?: 0
            feed.onPairedChanged(listOf(a))
            feed.refresh()
            assertEquals(driverPolls, h.coordinator.listRunsByInstanceId["a"] ?: 0)

            h.sessions.close("a")
            tick()
            tick()
            feed.onOwnershipChanged()

            // Monitor released ownership: no owner defers to a cursor now, so
            // the inbox polls this desktop again.
            assertEquals(null, h.ownership.ownerFor("a"))
            assertEquals(driverPolls + 1, h.coordinator.listRunsByInstanceId["a"] ?: 0)
            assertEquals(listOf("a-run-1"), feed.items.value.map { it.run.runId })
        } finally {
            h.close()
        }
    }
}
