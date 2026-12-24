package com.xdutsuay.chidori.coordinator.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure widget state + throttle coverage (COMPANION-FEATURE-GAPS.md §4 P2-2):
 * aggregate per-desktop counts honestly (empty/error states, no misleading
 * badge) and avoid repainting the home-screen widget on every tiny fluctuation.
 */
class CompanionWidgetStateTest {

    @Test
    fun `empty map produces an honest empty state with no badge`() {
        val state = companionWidgetState(emptyMap())

        assertEquals(CompanionWidgetStatus.EMPTY, state.status)
        assertTrue(state.isEmpty)
        assertFalse(state.isStale)
        assertFalse(state.isError)
        assertEquals(0, state.totalCount)
        assertEquals(0, state.badgeCount)
        assertEquals(emptyList<String>(), state.desktopNames)
        assertNull(state.topDesktopName)
        assertNull(state.topDesktopId)
        assertEquals(0, state.topDesktopCount)
    }

    @Test
    fun `paired desktops with zero counts stay empty with no misleading badge`() {
        val state = companionWidgetState(
            mapOf(
                "studio" to NeedsYouDesktopCount(0),
                "lab" to NeedsYouDesktopCount(0),
            ),
        )

        assertEquals(CompanionWidgetStatus.EMPTY, state.status)
        assertEquals(0, state.badgeCount)
        assertNull(state.topDesktopName)
    }

    @Test
    fun `counts aggregate across desktops and pick the top desktop deterministically`() {
        val state = companionWidgetState(
            mapOf(
                "studio" to NeedsYouDesktopCount(2),
                "lab" to NeedsYouDesktopCount(5),
                "alpha" to NeedsYouDesktopCount(5), // tie broken by name
                "idle" to NeedsYouDesktopCount(0),
            ),
        )

        assertEquals(CompanionWidgetStatus.ACTIVE, state.status)
        assertFalse(state.isEmpty)
        assertEquals(12, state.totalCount)
        assertEquals(12, state.badgeCount)
        assertEquals(listOf("alpha", "lab", "studio"), state.desktopNames)
        assertEquals("alpha", state.topDesktopName)
        assertEquals("alpha", state.topDesktopId)
        assertEquals(5, state.topDesktopCount)
        assertEquals(0, state.staleDesktopCount)
    }

    @Test
    fun `friendly desktop names are used while the instance key is kept for the link`() {
        val state = companionWidgetState(
            counts = mapOf(
                "discovered:192.168.1.5:8027" to NeedsYouDesktopCount(3),
                "manual:10.0.0.2:8027" to NeedsYouDesktopCount(1),
            ),
            displayNames = mapOf(
                "discovered:192.168.1.5:8027" to "Studio",
                "manual:10.0.0.2:8027" to "  ",
            ),
        )

        assertEquals(listOf("Studio", "manual:10.0.0.2:8027"), state.desktopNames)
        assertEquals("Studio", state.topDesktopName)
        assertEquals("discovered:192.168.1.5:8027", state.topDesktopId)
        assertEquals(4, state.totalCount)
    }

    @Test
    fun `blank keys are ignored and negative counts are clamped to zero`() {
        val state = companionWidgetState(
            mapOf(
                "" to NeedsYouDesktopCount(7),
                "studio" to NeedsYouDesktopCount(-3),
            ),
        )

        assertEquals(CompanionWidgetStatus.EMPTY, state.status)
        assertEquals(0, state.totalCount)
        assertEquals(0, state.badgeCount)
    }

    @Test
    fun `a stale desktop reports the error state while preserving last known counts`() {
        val state = companionWidgetState(
            mapOf(
                "studio" to NeedsYouDesktopCount(4, stale = true),
                "lab" to NeedsYouDesktopCount(1),
            ),
        )

        assertEquals(CompanionWidgetStatus.STALE, state.status)
        assertTrue(state.isStale)
        assertTrue(state.isError)
        assertEquals(1, state.staleDesktopCount)
        assertEquals(5, state.totalCount)
        assertEquals(5, state.badgeCount)
        assertEquals("studio", state.topDesktopName)
    }

    @Test
    fun `a stale desktop with zero count is not presented as a live empty state`() {
        val state = companionWidgetState(
            mapOf("studio" to NeedsYouDesktopCount(0, stale = true)),
        )

        assertEquals(CompanionWidgetStatus.STALE, state.status)
        assertFalse(state.isEmpty)
        assertTrue(state.isStale)
        assertEquals(0, state.badgeCount)
        assertNull(state.topDesktopName)
    }

    @Test
    fun `important transitions force an immediate refresh`() {
        val empty = companionWidgetState(emptyMap())
        val active = companionWidgetState(mapOf("studio" to NeedsYouDesktopCount(1)))
        val stale = companionWidgetState(mapOf("studio" to NeedsYouDesktopCount(1, stale = true)))
        val otherTop = companionWidgetState(
            mapOf("studio" to NeedsYouDesktopCount(1), "lab" to NeedsYouDesktopCount(2)),
        )

        assertTrue(active.requiresImmediateRefresh(null))
        assertTrue(active.requiresImmediateRefresh(empty))
        assertTrue(empty.requiresImmediateRefresh(active))
        assertTrue(stale.requiresImmediateRefresh(active))
        assertTrue(otherTop.requiresImmediateRefresh(active))

        // Pure count fluctuation with same status / top desktop is not urgent.
        val bumped = companionWidgetState(mapOf("studio" to NeedsYouDesktopCount(2)))
        assertFalse(bumped.requiresImmediateRefresh(active))
    }

    @Test
    fun `small fluctuations inside the window are throttled and flushed on the trailing edge`() {
        val throttle = CompanionWidgetUpdateThrottle(minIntervalMs = 5_000L)
        val shown = companionWidgetState(mapOf("studio" to NeedsYouDesktopCount(2)))

        assertTrue(throttle.shouldUpdate(1_000L))
        assertFalse(throttle.shouldUpdate(2_000L))
        assertFalse(throttle.shouldUpdate(4_000L))
        assertTrue(throttle.hasPending(6_000L))
        assertEquals(6_000L, throttle.nextUpdateAtMs())
        assertTrue(throttle.consumePending(6_000L))
        assertFalse(throttle.hasPending(6_000L))
        assertFalse(throttle.consumePending(6_000L))
        assertFalse(shown.requiresImmediateRefresh(shown))
    }

    @Test
    fun `tracker paints newest state on trailing flush and resets cleanly`() {
        val tracker = CompanionWidgetStateTracker(CompanionWidgetUpdateThrottle(minIntervalMs = 5_000L))
        val two = companionWidgetState(mapOf("studio" to NeedsYouDesktopCount(2)))
        val three = companionWidgetState(mapOf("studio" to NeedsYouDesktopCount(3)))

        assertTrue(tracker.onState(two, 1_000L))
        assertFalse(tracker.onState(three, 2_000L))
        assertEquals(4_000L, tracker.nextFlushDelayMs(2_000L))
        assertNull(tracker.consumePending(5_999L))
        assertEquals(three, tracker.consumePending(6_000L))

        tracker.reset()
        assertTrue(tracker.onState(three, 6_001L))
    }

    @Test
    fun `throttle handles backwards clock jumps and forced urgent updates`() {
        val throttle = CompanionWidgetUpdateThrottle(minIntervalMs = 5_000L)
        assertTrue(throttle.shouldUpdate(10_000L))
        assertFalse(throttle.shouldUpdate(12_000L))
        assertTrue(throttle.shouldUpdate(9_000L)) // clock moved backwards
        assertTrue(throttle.shouldUpdate(9_100L, force = true))
    }
}
