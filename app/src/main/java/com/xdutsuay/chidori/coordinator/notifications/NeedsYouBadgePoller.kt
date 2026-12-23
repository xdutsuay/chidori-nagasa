package com.xdutsuay.chidori.coordinator.notifications

import com.xdutsuay.chidori.coordinator.CoordinatorRepository
import com.xdutsuay.chidori.coordinator.model.AgentRunState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Foreground poll of paired desktops for needs_you runs so the hub badge /
 * home banner stay fresh without opening the monitor (pairing untouched).
 *
 * M5: per-desktop counts (never one last-writer-wins integer) and per-desktop
 * backoff via [DesktopPollBackoff] — an offline desktop is retried on an
 * exponential schedule instead of being hammered every cycle, and a desktop
 * that drops out keeps its last known count marked stale.
 */
class NeedsYouBadgePoller(
    private val coordinator: CoordinatorRepository,
    private val scope: CoroutineScope,
    private val isAppInForeground: () -> Boolean,
    private val pollMs: Long = DEFAULT_POLL_MS,
) {
    private var job: Job? = null

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch {
            // Kept outside the paired-list collection: Room re-emits the rows on
            // every metadata write (a probe's lastSeen, a pairing change), and a
            // restart must not wipe the backoff and hammer every desktop again.
            val backoff = DesktopPollBackoff(pollMs)
            val nextPollAt = mutableMapOf<String, Long>()
            coordinator.observePairedInstances().collectLatest { paired ->
                val ids = paired.mapTo(mutableSetOf()) { it.instanceId.value }
                NeedsYouBadgeStore.retainOnly(ids)
                backoff.retainOnly(ids)
                nextPollAt.keys.retainAll(ids)
                while (isActive) {
                    if (!isAppInForeground()) {
                        // Foreground-only (plan §4.2 rule 1): no requests in background.
                        delay(pollMs)
                        continue
                    }
                    val now = System.currentTimeMillis()
                    for (instance in paired) {
                        val id = instance.instanceId.value
                        if (now < (nextPollAt[id] ?: 0L)) continue
                        runCatching {
                            coordinator.listRuns(instance.instanceId)
                        }.onSuccess { runs ->
                            NeedsYouBadgeStore.setCount(
                                id,
                                runs.count { it.state == AgentRunState.NEEDS_YOU },
                            )
                            nextPollAt[id] = now + backoff.onSuccess(id)
                        }.onFailure {
                            // Keep the last known count visible, marked stale.
                            NeedsYouBadgeStore.markStale(id)
                            nextPollAt[id] = now + backoff.onFailure(id)
                        }
                    }
                    val earliest = nextPollAt.values.minOrNull()
                    delay(
                        if (earliest == null) {
                            pollMs
                        } else {
                            (earliest - System.currentTimeMillis()).coerceIn(TICK_MS, pollMs)
                        }
                    )
                }
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    companion object {
        const val DEFAULT_POLL_MS = 20_000L
        private const val TICK_MS = 1_000L
    }
}
