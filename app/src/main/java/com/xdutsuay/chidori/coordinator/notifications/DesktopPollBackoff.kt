package com.xdutsuay.chidori.coordinator.notifications

import com.xdutsuay.chidori.coordinator.ReconnectPolicy
import com.xdutsuay.chidori.coordinator.backoffDelayMillis
import kotlin.random.Random

/**
 * Per-desktop backoff for the needs-you badge/inbox pollers
 * (MULTI-DESKTOP-COMPANION-PLAN §4.2 rule 8, slice M5).
 *
 * Reuses the monitor's backoff policy ([backoffDelayMillis]) so a desktop that
 * is offline costs one request a minute instead of one every poll, while a
 * healthy desktop keeps the plain poll cadence. The poll interval is a floor:
 * backoff can only slow a desktop down, never speed the loop up.
 *
 * Not thread-safe: each poller drives it from its own coroutine.
 */
internal class DesktopPollBackoff(
    private val pollMs: Long,
    private val policy: ReconnectPolicy = ReconnectPolicy(
        baseDelayMillis = 5_000L,
        maxDelayMillis = 60_000L,
    ),
    private val jitter: () -> Double = { Random.nextDouble() },
) {
    private val attempts = mutableMapOf<String, Int>()

    /** A successful poll: back to the normal cadence. */
    fun onSuccess(instanceId: String): Long {
        attempts -= instanceId
        return pollMs
    }

    /** A failed poll: exponential step for this desktop only. */
    fun onFailure(instanceId: String): Long {
        val attempt = (attempts[instanceId] ?: 0) + 1
        attempts[instanceId] = attempt
        return maxOf(pollMs, backoffDelayMillis(attempt, policy, jitter()))
    }

    /** Forgets one desktop's failure streak (ownership hand-off / resync). */
    fun reset(instanceId: String) {
        attempts -= instanceId
    }

    fun retainOnly(instanceIds: Set<String>) {
        attempts.keys.retainAll(instanceIds)
    }
}
