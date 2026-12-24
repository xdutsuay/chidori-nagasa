package com.xdutsuay.chidori.coordinator.notifications

import com.xdutsuay.chidori.coordinator.CoordinatorMonitorSource
import com.xdutsuay.chidori.coordinator.model.PairedInstance

/** Posts a desktop's needs-you notification; implemented on `App` via [NeedsYouNotification]. */
internal fun interface NeedsYouNotificationPoster {
    fun post(instanceId: String, displayName: String, runId: String, reason: String)
}

/** Posts an opt-in completed/failed run result alert. */
internal fun interface RunResultNotificationPoster {
    fun post(instanceId: String, displayName: String, event: RunResultEvent)
}

/**
 * One consumer for `GET /notifications` shared by the monitor driver and the
 * badge poller (plan §4.2 rule 9 / §5.4). Only the current owner calls it for a
 * given desktop: the monitor long-polls (20 s wait) while held, and the badge
 * poller does a single catch-up (`waitMs = 0`) on ownership hand-off so events
 * that arrived while no monitor was active are dispatched exactly once.
 *
 * The cursor lives in [NeedsYouOwnership], not in a monitor session, so a
 * closed session never causes stale events to be replayed or skipped. A
 * response that returns after ownership transferred is discarded without
 * dispatching or moving the cursor, so the new owner's catch-up still sees it.
 */
internal class NeedsYouEventConsumer(
    private val ownership: NeedsYouOwnership,
    private val poster: NeedsYouNotificationPoster,
    private val runResultsEnabled: () -> Boolean = { false },
    private val resultPoster: RunResultNotificationPoster? = null,
) {
    suspend fun poll(
        coordinator: CoordinatorMonitorSource,
        instance: PairedInstance,
        waitMs: Long,
        owner: NeedsYouOwner,
    ): Int {
        val id = instance.instanceId.value
        val since = ownership.cursorFor(id)
        val page = coordinator.pollNotifications(instance.instanceId, since, waitMs)
        if (!ownership.isOwnedBy(id, owner)) return 0
        val fresh = page.events.filter { it.id > since }
        val cursor = maxOf(page.cursor, fresh.maxOfOrNull { it.id } ?: since)
        ownership.advanceCursor(id, cursor)
        val dispatched = dispatchNeedsYou(fresh) { runId, reason ->
            poster.post(id, instance.displayName, runId, reason)
        }
        if (dispatched > 0) {
            NeedsYouBadgeStore.bump(id, dispatched)
            // Uses the installed app context in production; no-op in JVM tests.
            CompanionWidgetUpdater.refresh(null)
        }
        // Opt-in completed/failed alerts from the same page; no extra poll.
        if (runResultsEnabled() && resultPoster != null) {
            dispatchRunResults(fresh) { result ->
                resultPoster.post(id, instance.displayName, result)
            }
        }
        return dispatched
    }
}
