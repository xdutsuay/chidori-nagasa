package com.xdutsuay.chidori.coordinator.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M5 backoff reuse: the badge/inbox pollers reuse the monitor's exponential
 * backoff policy, with the poll interval as a floor, so an offline desktop
 * converges to one request a minute instead of being hammered every cycle.
 */
class DesktopPollBackoffTest {

    private val pollMs = 20_000L

    private fun backoff(jitter: Double = 1.0) =
        DesktopPollBackoff(pollMs = pollMs, jitter = { jitter })

    @Test
    fun `success returns the plain poll cadence`() {
        val backoff = backoff()

        assertEquals(pollMs, backoff.onSuccess("desktop-a"))
    }

    @Test
    fun `backoff can only slow a desktop down, never below the poll interval`() {
        val backoff = backoff(jitter = 0.0)

        assertEquals(pollMs, backoff.onFailure("desktop-a"))
        assertEquals(pollMs, backoff.onFailure("desktop-a"))
        assertEquals(pollMs, backoff.onFailure("desktop-a"))
    }

    @Test
    fun `repeated failures grow to the sixty second ceiling`() {
        val backoff = backoff(jitter = 1.0)

        val delays = (1..6).map { backoff.onFailure("desktop-a") }

        assertEquals(listOf(20_000L, 20_000L, 20_000L, 40_000L, 60_000L, 60_000L), delays)
        assertEquals(60_000L, backoff.onFailure("desktop-a"))
    }

    @Test
    fun `success resets the streak`() {
        val backoff = backoff(jitter = 1.0)
        repeat(5) { backoff.onFailure("desktop-a") }

        assertEquals(pollMs, backoff.onSuccess("desktop-a"))
        assertEquals(pollMs, backoff.onFailure("desktop-a"))
    }

    @Test
    fun `each desktop has its own streak`() {
        val backoff = backoff(jitter = 1.0)
        repeat(5) { backoff.onFailure("desktop-a") }

        assertEquals(pollMs, backoff.onFailure("desktop-b"))
        assertTrue(backoff.onFailure("desktop-a") >= 60_000L)
    }

    @Test
    fun `retainOnly forgets desktops that are no longer paired`() {
        val backoff = backoff(jitter = 1.0)
        repeat(5) { backoff.onFailure("desktop-a") }

        backoff.retainOnly(setOf("desktop-b"))

        assertEquals(pollMs, backoff.onFailure("desktop-a"))
    }
}
