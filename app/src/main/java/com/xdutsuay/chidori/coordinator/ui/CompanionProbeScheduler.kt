package com.xdutsuay.chidori.coordinator.ui

import kotlin.math.min
import kotlin.random.Random

/**
 * Per-desktop probe scheduling for the Companion screen (MULTI-DESKTOP-COMPANION-PLAN
 * §4.2, slice M1). Replaces the old "first three rows in paired order" loop:
 * the active desktop is always first, failing desktops back off exponentially
 * (with jitter), the concurrency budget is capped, and no desktop starves
 * behind the cap because selection is by priority rather than list position.
 *
 * Everything here is foreground-only (plan §7 decision 7): [CompanionProbeScheduler]
 * selects nothing while backgrounded, and returning to the foreground clears
 * every backoff so the first pass resyncs immediately.
 */
internal data class CompanionProbeConfig(
    /** Probes that may be in flight at once (plan §4.2 rule 5). */
    val maxConcurrentProbes: Int = 3,
    /** Cadence for the active desktop while the hub/detail is visible. */
    val activeIntervalMillis: Long = 5_000L,
    /** Cadence for a healthy desktop that isn't the active one. */
    val idleIntervalMillis: Long = 30_000L,
    /** First retry delay after a failure; doubles per consecutive failure. */
    val backoffBaseMillis: Long = 5_000L,
    /** Ceiling for failure backoff and for auth/update-required states. */
    val backoffMaxMillis: Long = 60_000L,
    /** ± fraction applied to backoff delays so desktops don't retry in lockstep. */
    val jitterFraction: Double = 0.2,
)

/** One paired desktop as the probe scheduler sees it. */
internal data class ProbeCandidate(
    val instanceId: String,
    val active: Boolean = false,
    /**
     * Needs-you runs attributed to this desktop. The badge is still one
     * aggregate counter today, so this is 0 until per-desktop counts land in
     * M5; the ordering rule is in place and tested now.
     */
    val needsYouCount: Int = 0,
    val lastCheckedAtEpochMillis: Long? = null,
    val lastUsedAtEpochMillis: Long? = null,
    val consecutiveFailures: Int = 0,
    val state: CompanionLinkState = CompanionLinkState.DISCONNECTED,
)

/**
 * Delay before the next probe after a failure streak of [failures]:
 * 5 s, 10 s, 20 s, 40 s, then the 60 s cap, each ±
 * [CompanionProbeConfig.jitterFraction]. [jitter] is 0..1 (0.5 = no offset)
 * and injected so tests are deterministic. Returns 0 for no failures.
 */
internal fun probeBackoffMillis(
    failures: Int,
    config: CompanionProbeConfig = CompanionProbeConfig(),
    jitter: Double = 0.5,
): Long {
    if (failures <= 0) return 0L
    val exponent = min(failures - 1, 30)
    val shifted = if (config.backoffBaseMillis > (Long.MAX_VALUE shr exponent)) {
        Long.MAX_VALUE
    } else {
        config.backoffBaseMillis shl exponent
    }
    val ceiling = min(shifted, config.backoffMaxMillis)
    val spread = (ceiling * config.jitterFraction).toLong()
    if (spread <= 0L) return ceiling
    val offset = ((jitter.coerceIn(0.0, 1.0) * 2.0 - 1.0) * spread).toLong()
    return (ceiling + offset).coerceIn(1L, config.backoffMaxMillis)
}

/** Healthy cadence: the active desktop polls fast, every other desktop slowly. */
internal fun probeBaselineMillis(
    candidate: ProbeCandidate,
    config: CompanionProbeConfig = CompanionProbeConfig(),
): Long = if (candidate.active) config.activeIntervalMillis else config.idleIntervalMillis

/**
 * Delay before this desktop's next probe, from its current link state:
 * AUTH_LOST / UPDATE_REQUIRED park at the ceiling until the user acts (never
 * hammer a 401), failure streaks back off exponentially, healthy links use
 * the baseline cadence.
 */
internal fun probeDelayMillis(
    candidate: ProbeCandidate,
    config: CompanionProbeConfig = CompanionProbeConfig(),
    jitter: Double = 0.5,
): Long = when {
    candidate.state == CompanionLinkState.AUTH_LOST ||
        candidate.state == CompanionLinkState.UPDATE_REQUIRED -> config.backoffMaxMillis
    candidate.consecutiveFailures > 0 -> probeBackoffMillis(candidate.consecutiveFailures, config, jitter)
    else -> probeBaselineMillis(candidate, config)
}

/**
 * Probe order (plan §4.2 rule 6): the active desktop first, then desktops
 * with needs-you runs, then the most recently used, then the least recently
 * checked (never-probed first) so a desktop can't starve beyond the cap, then
 * id for determinism.
 */
internal fun probeComparator(): Comparator<ProbeCandidate> =
    compareByDescending<ProbeCandidate> { it.active }
        .thenByDescending { it.needsYouCount }
        .thenByDescending { it.lastUsedAtEpochMillis ?: Long.MIN_VALUE }
        .thenBy { it.lastCheckedAtEpochMillis ?: Long.MIN_VALUE }
        .thenBy { it.instanceId }

/**
 * Stateful bookkeeping around the pure rules above: when each desktop is
 * next due, which probes are in flight, and whether the app is in the
 * foreground. The ViewModel's loop stays a thin driver.
 *
 * Not thread-safe: the probe loop and its children run on the ViewModel's
 * main dispatcher.
 */
internal class CompanionProbeScheduler(
    private val config: CompanionProbeConfig = CompanionProbeConfig(),
    private val jitter: () -> Double = { Random.nextDouble() },
) {
    private val nextProbeAtEpochMillis = mutableMapOf<String, Long>()
    private val inFlight = mutableSetOf<String>()
    private var foreground = true

    fun isInFlight(instanceId: String): Boolean = instanceId in inFlight

    /**
     * Foreground resync: forget every backoff so the first pass after
     * returning probes everything immediately (plan §7 decision 7).
     */
    fun onForeground() {
        foreground = true
        nextProbeAtEpochMillis.clear()
    }

    fun onBackground() {
        foreground = false
    }

    /** Forget one desktop's backoff ("Retry now" / "Reconnect"). */
    fun retryNow(instanceId: String) {
        nextProbeAtEpochMillis -= instanceId
    }

    /**
     * Due probes for this cycle, ordered by [probeComparator] and capped by
     * the concurrency budget. Desktops left out stay due and are picked up on
     * the next cycle, so none starves.
     */
    fun select(now: Long, candidates: List<ProbeCandidate>): List<ProbeCandidate> {
        if (!foreground) return emptyList()
        val openSlots = config.maxConcurrentProbes - inFlight.size
        if (openSlots <= 0) return emptyList()
        return candidates
            .asSequence()
            .filter { it.instanceId !in inFlight }
            .filter { (nextProbeAtEpochMillis[it.instanceId] ?: Long.MIN_VALUE) <= now }
            .sortedWith(probeComparator())
            .take(openSlots)
            .toList()
    }

    fun onProbeStarted(instanceId: String) {
        inFlight += instanceId
    }

    /** Records the outcome: the probe leaves in-flight and the next due time follows [link]. */
    fun onProbeResult(now: Long, candidate: ProbeCandidate, link: CompanionLinkInfo) {
        inFlight -= candidate.instanceId
        val updated = candidate.copy(
            consecutiveFailures = link.consecutiveFailures,
            state = link.state,
            lastCheckedAtEpochMillis = link.lastCheckedAtEpochMillis,
        )
        nextProbeAtEpochMillis[candidate.instanceId] =
            now + probeDelayMillis(updated, config, jitter())
    }

    /** Clears in-flight without scheduling (cancelled probe). */
    fun onProbeCancelled(instanceId: String) {
        inFlight -= instanceId
    }
}
