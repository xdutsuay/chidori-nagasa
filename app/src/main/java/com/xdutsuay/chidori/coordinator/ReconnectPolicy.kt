package com.xdutsuay.chidori.coordinator

import kotlin.math.min
import kotlin.random.Random

/**
 * Exponential backoff with jitter for the Companion reconnect loops
 * (monitor polling and the remote chat socket).
 *
 * Foreground-only by design (plan §7 decision 7): nothing here schedules
 * background work. The loops live in the process-owned `CompanionMonitorDriver`
 * and stop when the app leaves the foreground; they restart from attempt 0 on
 * return so a network that came back while the app was away is retried
 * immediately.
 */
data class ReconnectPolicy(
    val baseDelayMillis: Long = 1_000L,
    val maxDelayMillis: Long = 15_000L,
) {
    init {
        require(baseDelayMillis > 0) { "baseDelayMillis must be positive" }
        require(maxDelayMillis >= baseDelayMillis) { "maxDelayMillis must be >= baseDelayMillis" }
    }
}

/**
 * Delay before retry [attempt] (1-based): `base`, `2x base`, `4x base` …
 * capped at [ReconnectPolicy.maxDelayMillis], then "equal jitter" inside the
 * top half of that window ([jitter] in 0..1, 0 = half the window, 1 = the
 * full window).
 *
 * Jitter matters here because the monitor poll, the needs-you long-poll and
 * the chat socket all fail together when Wi-Fi drops; without it they would
 * retry in lockstep the moment it returns. Returns 0 for attempt <= 0.
 */
fun backoffDelayMillis(
    attempt: Int,
    policy: ReconnectPolicy = ReconnectPolicy(),
    jitter: Double,
): Long {
    if (attempt <= 0) return 0L
    val exponent = min(attempt - 1, 30)
    val shifted = if (policy.baseDelayMillis > (Long.MAX_VALUE shr exponent)) {
        Long.MAX_VALUE
    } else {
        policy.baseDelayMillis shl exponent
    }
    val ceiling = min(shifted, policy.maxDelayMillis)
    if (ceiling <= 0L) return 0L
    val half = ceiling / 2
    val jittered = half + (half * jitter.coerceIn(0.0, 1.0)).toLong()
    return jittered.coerceIn(1L, ceiling)
}

/**
 * Mutable attempt counter around [backoffDelayMillis]. One per reconnectable
 * loop; [reset] on any success so the next failure starts at the base delay.
 * Not thread-safe — the loops that use it run on the ViewModel's dispatcher.
 */
class ReconnectBackoff(
    private val policy: ReconnectPolicy = ReconnectPolicy(),
    private val jitter: () -> Double = { Random.nextDouble() },
) {
    var attempt: Int = 0
        private set

    fun nextDelayMillis(): Long {
        attempt += 1
        return backoffDelayMillis(attempt, policy, jitter())
    }

    fun reset() {
        attempt = 0
    }
}
