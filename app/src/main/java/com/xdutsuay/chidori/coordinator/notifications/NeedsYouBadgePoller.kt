package com.xdutsuay.chidori.coordinator.notifications

import android.content.Context
import com.xdutsuay.chidori.coordinator.CoordinatorMonitorSource
import com.xdutsuay.chidori.coordinator.model.AgentRunState
import com.xdutsuay.chidori.coordinator.model.PairedInstance
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Foreground poll of paired desktops for needs_you runs so the hub badge /
 * home banner stay fresh without opening the monitor (pairing untouched).
 *
 * M5: per-desktop counts (never one last-writer-wins integer) and per-desktop
 * backoff via [DesktopPollBackoff] — an offline desktop is retried on an
 * exponential schedule instead of being hammered every cycle, and a desktop
 * that drops out keeps its last known count marked stale.
 *
 * Ownership (plan §4.2 rule 9 / §5.3): a desktop with an actively held monitor
 * session is owned by [NeedsYouOwner.MONITOR] — its authoritative needs-you
 * cursor and `/runs` poll cover that desktop, so this poller neither polls nor
 * writes the badge for it. When the monitor closes or the app backgrounds, the
 * poller claims [NeedsYouOwner.BADGE] and performs one immediate `/notifications`
 * catch-up (advancing the shared cursor) before resuming `/runs` polling, so no
 * events are lost and no stale in-flight write can overwrite a monitor's count.
 */
internal class NeedsYouBadgePoller(
    private val coordinator: CoordinatorMonitorSource,
    private val ownership: NeedsYouOwnership,
    private val events: NeedsYouEventConsumer,
    private val scope: CoroutineScope,
    private val isAppInForeground: () -> Boolean,
    private val pollMs: Long = DEFAULT_POLL_MS,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    /** Optional app context for widget refreshes; null in JVM unit tests. */
    private val widgetContext: Context? = null,
) {
    private var job: Job? = null
    private var wake: Channel<Unit>? = null

    /** Called by App lifecycle callbacks so foreground transitions wake the loop immediately. */
    fun onForegroundChanged() {
        wake?.trySend(Unit)
    }

    /** Backoff and retry budget kept outside Room re-emissions. */
    private class PollState(private val pollMs: Long) {
        val backoff = DesktopPollBackoff(pollMs)
        val nextPollAt = mutableMapOf<String, Long>()
        val caughtUp = mutableSetOf<String>()
        var previousMonitorOwned = emptySet<String>()
        var wasForeground = false
    }

    fun start() {
        if (job?.isActive == true) return
        val wake = Channel<Unit>(Channel.CONFLATED)
        this.wake = wake
        job = scope.launch {
            val state = PollState(pollMs)
            var paired = emptyList<PairedInstance>()
            var pairedKnown = false
            var owners = emptyMap<String, NeedsYouOwner>()

            launch {
                coordinator.observePairedInstances().collect { list ->
                    paired = list
                    pairedKnown = true
                    wake.trySend(Unit)
                }
            }
            launch {
                ownership.owners.collect { map ->
                    owners = map
                    wake.trySend(Unit)
                }
            }
            while (isActive) {
                val delayMs = try {
                    runCycle(paired, pairedKnown, owners, state)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // A single bad poll must never kill the process-wide poller.
                    pollMs
                }
                withTimeoutOrNull(delayMs.coerceIn(TICK_MS, pollMs)) { wake.receive() }
            }
        }
    }

    private suspend fun runCycle(
        paired: List<PairedInstance>,
        pairedKnown: Boolean,
        owners: Map<String, NeedsYouOwner>,
        state: PollState,
    ): Long {
        val ids = paired.mapTo(mutableSetOf()) { it.instanceId.value }
        // Never prune owners/counts from an empty initial snapshot before Room
        // has emitted: that would wipe an active monitor's ownership claim.
        if (pairedKnown) {
            NeedsYouBadgeStore.retainOnly(ids)
            CompanionWidgetUpdater.refresh(widgetContext)
            state.backoff.retainOnly(ids)
            state.nextPollAt.keys.retainAll(ids)
            state.caughtUp.retainAll(ids)
            ownership.retainOnly(ids)
        }

        // Fresh ownership transfer from a monitor: catch up immediately and
        // forget the old retry budget rather than waiting out backoff. Tracking
        // MONITOR releases (instead of BADGE claims) avoids re-triggering on
        // our own claims while the owners snapshot catches up.
        val monitorOwned = owners.filterValues { it == NeedsYouOwner.MONITOR }.keys
        val releasedByMonitor = state.previousMonitorOwned - monitorOwned
        state.previousMonitorOwned = monitorOwned
        releasedByMonitor.forEach { id ->
            state.caughtUp -= id
            state.nextPollAt.remove(id)
            state.backoff.reset(id)
        }
        val badgeOwned = owners.filterValues { it == NeedsYouOwner.BADGE }.keys

        val foreground = isAppInForeground()
        if (foreground && !state.wasForeground) {
            // Foreground resync: poll every badge-owned desktop right away and
            // drain any events that arrived while the app was backgrounded.
            state.nextPollAt.clear()
            state.caughtUp -= badgeOwned
        }
        if (!foreground) {
            badgeOwned.forEach { ownership.release(it, NeedsYouOwner.BADGE) }
            state.caughtUp.clear()
            state.wasForeground = false
            return pollMs
        }
        state.wasForeground = true

        val now = nowMillis()
        for (instance in paired) {
            val id = instance.instanceId.value
            when (ownership.ownerFor(id)) {
                NeedsYouOwner.MONITOR -> continue // monitor's cursor is authoritative
                null -> if (!ownership.claimIfUnowned(id, NeedsYouOwner.BADGE)) continue
                NeedsYouOwner.BADGE -> Unit
            }
            if (now < (state.nextPollAt[id] ?: 0L)) continue
            if (id !in state.caughtUp) {
                // Single catch-up when taking over from a monitor: advances the
                // shared cursor and dispatches events that happened while this
                // desktop had no active monitor. Desktops that never had a
                // cursor skip this (no replay of their historical event log).
                if (ownership.hasCursor(id)) {
                    val caughtUp = runCatching {
                        events.poll(coordinator, instance, waitMs = 0L, NeedsYouOwner.BADGE)
                    }
                    if (caughtUp.isSuccess) state.caughtUp += id
                } else {
                    state.caughtUp += id
                }
            }
            val result = runCatching {
                coordinator.listRuns(instance.instanceId)
            }
            // The monitor may have claimed this desktop while the poll was in
            // flight; discard the stale result instead of writing its badge.
            if (!ownership.isOwnedBy(id, NeedsYouOwner.BADGE)) continue
            result.onSuccess { runs ->
                NeedsYouBadgeStore.setCount(
                    id,
                    runs.count { it.state == AgentRunState.NEEDS_YOU },
                )
                CompanionWidgetUpdater.refresh(widgetContext)
                state.nextPollAt[id] = now + state.backoff.onSuccess(id)
            }.onFailure {
                // Keep the last known count visible, marked stale.
                NeedsYouBadgeStore.markStale(id)
                CompanionWidgetUpdater.refresh(widgetContext)
                state.nextPollAt[id] = now + state.backoff.onFailure(id)
            }
        }
        val earliest = state.nextPollAt.values.minOrNull()
        return if (earliest == null) {
            pollMs
        } else {
            (earliest - nowMillis()).coerceIn(TICK_MS, pollMs)
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        wake = null
    }

    companion object {
        const val DEFAULT_POLL_MS = 20_000L
        private const val TICK_MS = 1_000L
    }
}
