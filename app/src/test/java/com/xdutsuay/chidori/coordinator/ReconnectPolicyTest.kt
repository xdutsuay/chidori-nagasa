package com.xdutsuay.chidori.coordinator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deterministic coverage for the exponential-backoff-with-jitter used by the
 * monitor poll and the chat reconnect loop: sequence, cap, jitter bounds and
 * reset-on-success.
 */
class ReconnectPolicyTest {

    private val policy = ReconnectPolicy(baseDelayMillis = 1_000L, maxDelayMillis = 15_000L)

    @Test
    fun `no delay before the first retry`() {
        assertEquals(0L, backoffDelayMillis(attempt = 0, policy = policy, jitter = 0.5))
        assertEquals(0L, backoffDelayMillis(attempt = -3, policy = policy, jitter = 0.5))
    }

    @Test
    fun `jitter stays inside the top half of the exponential window`() {
        // attempt 1: window 1000 -> [500, 1000]
        assertEquals(500L, backoffDelayMillis(1, policy, jitter = 0.0))
        assertEquals(750L, backoffDelayMillis(1, policy, jitter = 0.5))
        assertEquals(1_000L, backoffDelayMillis(1, policy, jitter = 1.0))

        // attempt 2 doubles: [1000, 2000]
        assertEquals(1_000L, backoffDelayMillis(2, policy, jitter = 0.0))
        assertEquals(2_000L, backoffDelayMillis(2, policy, jitter = 1.0))

        // attempt 4: [4000, 8000]
        assertEquals(4_000L, backoffDelayMillis(4, policy, jitter = 0.0))
        assertEquals(8_000L, backoffDelayMillis(4, policy, jitter = 1.0))
    }

    @Test
    fun `delay is capped at maxDelayMillis no matter how many attempts`() {
        // attempt 5 would be 16000 uncapped; the cap is 15000 -> [7500, 15000].
        assertEquals(7_500L, backoffDelayMillis(5, policy, jitter = 0.0))
        assertEquals(15_000L, backoffDelayMillis(5, policy, jitter = 1.0))
        assertEquals(15_000L, backoffDelayMillis(500, policy, jitter = 1.0))
        assertEquals(7_500L, backoffDelayMillis(Int.MAX_VALUE, policy, jitter = 0.0))
    }

    @Test
    fun `out of range jitter is clamped instead of overflowing the window`() {
        assertEquals(1_000L, backoffDelayMillis(1, policy, jitter = 9.0))
        assertEquals(500L, backoffDelayMillis(1, policy, jitter = -9.0))
    }

    @Test
    fun `a tiny policy still honours its own base and cap`() {
        val tiny = ReconnectPolicy(baseDelayMillis = 100L, maxDelayMillis = 500L)
        assertEquals(50L, backoffDelayMillis(1, tiny, jitter = 0.0))
        assertEquals(100L, backoffDelayMillis(1, tiny, jitter = 1.0))
        assertEquals(200L, backoffDelayMillis(3, tiny, jitter = 0.0))
        assertEquals(500L, backoffDelayMillis(10, tiny, jitter = 1.0))
    }

    @Test
    fun `backoff sequence grows to the cap and resets on success`() {
        val backoff = ReconnectBackoff(policy) { 0.0 } // deterministic minimum jitter

        assertEquals(500L, backoff.nextDelayMillis())
        assertEquals(1_000L, backoff.nextDelayMillis())
        assertEquals(2_000L, backoff.nextDelayMillis())
        assertEquals(4_000L, backoff.nextDelayMillis())
        assertEquals(7_500L, backoff.nextDelayMillis())
        assertEquals(7_500L, backoff.nextDelayMillis())
        assertEquals(6, backoff.attempt)

        backoff.reset()

        assertEquals(0, backoff.attempt)
        assertEquals(500L, backoff.nextDelayMillis())
    }

    @Test
    fun `every attempt in a long run stays within the policy bounds`() {
        val backoff = ReconnectBackoff(policy) { 0.7 }
        repeat(30) {
            val delay = backoff.nextDelayMillis()
            assertTrue("delay $delay below half of base", delay >= policy.baseDelayMillis / 2)
            assertTrue("delay $delay above cap", delay <= policy.maxDelayMillis)
        }
    }
}
