package com.xdutsuay.chidori.coordinator.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-logic coverage for the M1 per-desktop probe scheduler: backoff
 * sequence/cap/jitter, priority ordering, concurrency cap, no starvation,
 * auth-lost parking and foreground resync (MULTI-DESKTOP-COMPANION-PLAN §4.2).
 */
class CompanionProbeSchedulerTest {

    private val config = CompanionProbeConfig(
        maxConcurrentProbes = 3,
        activeIntervalMillis = 5_000L,
        idleIntervalMillis = 30_000L,
        backoffBaseMillis = 5_000L,
        backoffMaxMillis = 60_000L,
        jitterFraction = 0.2,
    )

    @Test
    fun `backoff doubles from five seconds to the sixty second cap`() {
        assertEquals(5_000L, probeBackoffMillis(1, config, jitter = 0.5))
        assertEquals(10_000L, probeBackoffMillis(2, config, jitter = 0.5))
        assertEquals(20_000L, probeBackoffMillis(3, config, jitter = 0.5))
        assertEquals(40_000L, probeBackoffMillis(4, config, jitter = 0.5))
        assertEquals(60_000L, probeBackoffMillis(5, config, jitter = 0.5))
        assertEquals(60_000L, probeBackoffMillis(50, config, jitter = 0.5))
        assertEquals(0L, probeBackoffMillis(0, config))
    }

    @Test
    fun `jitter stays within twenty percent of each exponential step`() {
        // failure 1: 5 s ± 1 s
        assertEquals(4_000L, probeBackoffMillis(1, config, jitter = 0.0))
        assertEquals(6_000L, probeBackoffMillis(1, config, jitter = 1.0))
        // failure 3: 20 s ± 4 s
        assertEquals(16_000L, probeBackoffMillis(3, config, jitter = 0.0))
        assertEquals(24_000L, probeBackoffMillis(3, config, jitter = 1.0))
        // the cap is never exceeded, even with maximum jitter
        assertEquals(60_000L, probeBackoffMillis(6, config, jitter = 1.0))
        // out-of-range jitter is clamped, not wrapped
        assertEquals(4_000L, probeBackoffMillis(1, config, jitter = -9.0))
        assertEquals(6_000L, probeBackoffMillis(1, config, jitter = 9.0))
    }

    @Test
    fun `healthy links use the active and idle baselines`() {
        assertEquals(5_000L, probeDelayMillis(ProbeCandidate("a", active = true), config))
        assertEquals(30_000L, probeDelayMillis(ProbeCandidate("b"), config))
    }

    @Test
    fun `auth lost and update required park at the sixty second ceiling`() {
        val authLost = ProbeCandidate(
            instanceId = "a",
            state = CompanionLinkState.AUTH_LOST,
            consecutiveFailures = 2,
        )
        val update = ProbeCandidate(
            instanceId = "b",
            state = CompanionLinkState.UPDATE_REQUIRED,
            consecutiveFailures = 1,
        )
        assertEquals(60_000L, probeDelayMillis(authLost, config, jitter = 0.0))
        assertEquals(60_000L, probeDelayMillis(update, config, jitter = 0.0))
    }

    @Test
    fun `priority is active then needs you then recently used then oldest checked`() {
        val active = ProbeCandidate("active", active = true, lastCheckedAtEpochMillis = 900)
        val needsYou = ProbeCandidate("needs", needsYouCount = 2, lastCheckedAtEpochMillis = 800)
        val used = ProbeCandidate("used", lastUsedAtEpochMillis = 500, lastCheckedAtEpochMillis = 700)
        val old = ProbeCandidate("old", lastCheckedAtEpochMillis = 100)
        val fresh = ProbeCandidate("fresh", lastCheckedAtEpochMillis = 950)

        val ordered = listOf(fresh, old, used, needsYou, active)
            .sortedWith(probeComparator())
            .map { it.instanceId }

        assertEquals(listOf("active", "needs", "used", "old", "fresh"), ordered)
    }

    @Test
    fun `never-checked desktops sort ahead of checked ones at equal priority`() {
        val checked = ProbeCandidate("checked", lastCheckedAtEpochMillis = 100)
        val never = ProbeCandidate("never", lastCheckedAtEpochMillis = null)

        val ordered = listOf(checked, never).sortedWith(probeComparator())

        assertEquals(listOf("never", "checked"), ordered.map { it.instanceId })
    }

    @Test
    fun `select caps concurrency and never launches a duplicate in-flight probe`() {
        val scheduler = CompanionProbeScheduler(config) { 0.5 }
        val candidates = (1..5).map { ProbeCandidate("d$it") }

        val first = scheduler.select(now = 0L, candidates = candidates)
        assertEquals(3, first.size)
        first.forEach { scheduler.onProbeStarted(it.instanceId) }

        // All slots are busy: nothing is returned even though more are due.
        assertTrue(scheduler.select(now = 0L, candidates = candidates).isEmpty())

        first.forEach { scheduler.onProbeResult(0L, it, linkAfterProbeSuccess(0L)) }

        val second = scheduler.select(now = 1_000L, candidates = candidates)
        assertEquals(setOf("d4", "d5"), second.map { it.instanceId }.toSet())
    }

    @Test
    fun `no starvation - every desktop is probed across cycles`() {
        val scheduler = CompanionProbeScheduler(config) { 0.5 }
        val candidates = (1..10).map { ProbeCandidate("d$it") }
        val probed = mutableSetOf<String>()
        var now = 0L

        repeat(4) {
            scheduler.select(now, candidates).forEach { candidate ->
                probed += candidate.instanceId
                scheduler.onProbeStarted(candidate.instanceId)
                scheduler.onProbeResult(now, candidate, linkAfterProbeSuccess(now))
            }
            now += 1_000L
        }

        assertEquals((1..10).map { "d$it" }.toSet(), probed)
    }

    @Test
    fun `a failing desktop backs off while a healthy one keeps its cadence`() {
        val scheduler = CompanionProbeScheduler(config) { 0.5 }
        val failing = ProbeCandidate("failing")
        val healthy = ProbeCandidate("healthy", active = true)

        scheduler.onProbeStarted("failing")
        scheduler.onProbeResult(0L, failing, linkAfterProbeFailure(null, "timeout", 0L))

        // First failure: 5 s backoff, while the healthy active desktop stays due.
        assertTrue(scheduler.select(4_999L, listOf(failing)).isEmpty())
        assertEquals(1, scheduler.select(4_999L, listOf(healthy)).size)
        assertEquals(1, scheduler.select(5_000L, listOf(failing)).size)

        // Second failure doubles to 10 s.
        val twoFailures = CompanionLinkInfo(
            state = CompanionLinkState.RECONNECTING,
            consecutiveFailures = 2,
            lastCheckedAtEpochMillis = 5_000L,
        )
        scheduler.onProbeStarted("failing")
        scheduler.onProbeResult(5_000L, failing, twoFailures)

        assertTrue(scheduler.select(14_999L, listOf(failing)).isEmpty())
        assertEquals(1, scheduler.select(15_000L, listOf(failing)).size)
    }

    @Test
    fun `auth lost is not hammered - it waits out the ceiling`() {
        val scheduler = CompanionProbeScheduler(config) { 0.5 }
        val lost = ProbeCandidate("lost")

        scheduler.onProbeStarted("lost")
        scheduler.onProbeResult(
            0L,
            lost,
            linkAfterProbeFailure(null, "HTTP 401", 0L, authLost = true),
        )

        assertTrue(scheduler.select(59_999L, listOf(lost)).isEmpty())
        assertEquals(1, scheduler.select(60_000L, listOf(lost)).size)
    }

    @Test
    fun `background selects nothing and foreground resets every backoff`() {
        val scheduler = CompanionProbeScheduler(config) { 0.5 }
        val candidate = ProbeCandidate("d1")

        scheduler.onProbeStarted("d1")
        scheduler.onProbeResult(
            0L,
            candidate,
            CompanionLinkInfo(state = CompanionLinkState.AUTH_LOST, consecutiveFailures = 3),
        )

        scheduler.onBackground()
        assertTrue(scheduler.select(120_000L, listOf(candidate)).isEmpty())

        scheduler.onForeground()
        assertEquals(1, scheduler.select(1_000L, listOf(candidate)).size)
    }

    @Test
    fun `retry now forgets one desktop's backoff only`() {
        val scheduler = CompanionProbeScheduler(config) { 0.5 }
        val a = ProbeCandidate("a")
        val b = ProbeCandidate("b")

        listOf(a, b).forEach {
            scheduler.onProbeStarted(it.instanceId)
            scheduler.onProbeResult(0L, it, CompanionLinkInfo(state = CompanionLinkState.ERROR, consecutiveFailures = 3))
        }
        assertTrue(scheduler.select(1_000L, listOf(a, b)).isEmpty())

        scheduler.retryNow("a")

        assertEquals(listOf("a"), scheduler.select(1_000L, listOf(a, b)).map { it.instanceId })
    }
}
