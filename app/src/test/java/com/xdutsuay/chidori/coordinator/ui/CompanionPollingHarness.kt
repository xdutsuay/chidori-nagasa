@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.xdutsuay.chidori.coordinator.ui

import com.xdutsuay.chidori.coordinator.FakeCoordinatorMonitorSource
import com.xdutsuay.chidori.coordinator.model.CompanionNotificationEvent
import com.xdutsuay.chidori.coordinator.model.NotificationsPage
import com.xdutsuay.chidori.coordinator.model.PairedInstance
import com.xdutsuay.chidori.coordinator.notifications.NeedsYouBadgePoller
import com.xdutsuay.chidori.coordinator.notifications.NeedsYouEventConsumer
import com.xdutsuay.chidori.coordinator.notifications.NeedsYouNotificationPoster
import com.xdutsuay.chidori.coordinator.notifications.NeedsYouOwnership
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent

/**
 * Shared test rig for the process-wide driver, badge poller and inbox feed:
 * all three share the same [CompanionSessions], [NeedsYouOwnership] and
 * [NeedsYouEventConsumer] exactly as they do on `App`.
 *
 * Uses [TestCoroutineScheduler] from the enclosing `runTest` so virtual time
 * advances the driver, badge poller and inbox feed together.
 */
internal class CompanionPollingHarness(
    paired: List<PairedInstance>,
    scheduler: TestCoroutineScheduler,
    private val pollMs: Long = 20_000L,
) {
    val dispatcher = StandardTestDispatcher(scheduler)
    val coordinator = FakeCoordinatorMonitorSource(paired)
    val sessions = CompanionSessions()
    val ownership = NeedsYouOwnership()
    val posted = mutableListOf<Triple<String, String, String>>()
    val events = NeedsYouEventConsumer(
        ownership = ownership,
        poster = NeedsYouNotificationPoster { id, _, runId, _ ->
            posted += Triple(id, runId, "reason")
        },
    )
    val scope = CoroutineScope(this.dispatcher)

    var foreground = true
    var now = 1_000_000L

    /** Mirrors App's Activity lifecycle wiring for both foreground pollers. */
    fun updateForeground(value: Boolean) {
        foreground = value
        if (value) driver.onForeground() else driver.onBackground()
        badgePoller.onForegroundChanged()
    }

    val driver = CompanionMonitorDriver(
        coordinator = coordinator,
        sessions = sessions,
        ownership = ownership,
        events = events,
        scope = scope,
        isAppInForeground = { foreground },
    )

    val badgePoller = NeedsYouBadgePoller(
        coordinator = coordinator,
        ownership = ownership,
        events = events,
        scope = scope,
        isAppInForeground = { foreground },
        pollMs = pollMs,
        nowMillis = { now },
    )

    fun event(id: Long, runId: String, state: String = "needs_you") =
        CompanionNotificationEvent(id, runId, state, "approval needed", now)

    fun page(vararg events: CompanionNotificationEvent, cursor: Long) =
        NotificationsPage(events.toList(), cursor)

    fun close() {
        badgePoller.stop()
        driver.stop()
        sessions.clear()
        ownership.clear()
    }
}

/** Advances one virtual tick so one fake network round-trip (1–20 ms) completes. */
internal fun TestScope.tick() {
    advanceTimeBy(20L)
    runCurrent()
}
