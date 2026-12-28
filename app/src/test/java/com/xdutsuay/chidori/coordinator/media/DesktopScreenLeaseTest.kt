package com.xdutsuay.chidori.coordinator.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure §3.2 lease + frame-budget rules; no Android or desktop required. */
class DesktopScreenLeaseTest {

    private fun lease(
        budget: DesktopScreenBudget = DesktopScreenBudget(),
        initiallyForeground: Boolean = true,
    ): Pair<DesktopScreenLease, MutableBoolean> {
        val foreground = MutableBoolean(initiallyForeground)
        return DesktopScreenLease(budget = budget, clock = { 0L }, isForeground = { foreground.value }) to foreground
    }

    private class MutableBoolean(var value: Boolean)

    @Test
    fun `start requires foreground and explicit user action`() {
        val (foregroundLease, foreground) = lease(initiallyForeground = false)
        assertFalse(foregroundLease.start(0L))
        assertEquals(DesktopScreenLeaseState.IDLE, foregroundLease.snapshot(0L).state)
        assertNull(foregroundLease.snapshot(0L).startedAtEpochMillis)

        foreground.value = true
        assertTrue(foregroundLease.start(1_000L))
        assertEquals(DesktopScreenLeaseState.ACTIVE, foregroundLease.snapshot(1_000L).state)
        assertEquals(1_000L, foregroundLease.snapshot(1_000L).startedAtEpochMillis)
        assertFalse("already active", foregroundLease.start(1_001L))
    }

    @Test
    fun `stop ends lease and allows a fresh explicit start`() {
        val (subject, _) = lease()
        assertTrue(subject.start(100L))
        assertTrue(subject.beginFrame(100L))
        assertEquals(DesktopScreenLeaseCloseReason.USER_STOP, subject.stop(200L))
        assertFalse(subject.snapshot(200L).isActive)
        assertFalse("in-flight slot released", subject.snapshot(200L).frameInFlight)
        assertEquals(DesktopScreenLeaseState.CLOSED, subject.snapshot(200L).state)
        assertTrue(subject.start(300L))
        assertEquals(DesktopScreenLeaseState.ACTIVE, subject.snapshot(300L).state)
    }

    @Test
    fun `idle timeout fires at 30 seconds without user interaction`() {
        val (subject, _) = lease()
        assertTrue(subject.start(0L))
        assertNull(subject.check(29_999L))
        assertEquals(30_000L, subject.snapshot(0L).idleClosesAtEpochMillis)
        assertEquals(DesktopScreenLeaseCloseReason.IDLE_TIMEOUT, subject.check(30_000L))
        assertNull("idempotent close", subject.check(30_001L))
    }

    @Test
    fun `user interaction refreshes idle window but frame arrival does not`() {
        val (subject, _) = lease()
        assertTrue(subject.start(0L))
        assertNull(subject.onInteraction(29_000L))
        assertNull(subject.check(58_999L))
        // Frames arriving at 2 fps until 58.5 s must NOT extend the 30 s idle window.
        var t = 29_000L
        while (t <= 58_000L) {
            assertTrue(subject.beginFrame(t))
            assertTrue(subject.endFrame())
            t += 500L
        }
        assertEquals(DesktopScreenLeaseCloseReason.IDLE_TIMEOUT, subject.check(59_000L))
    }

    @Test
    fun `five minute hard expiry wins over continuous interaction`() {
        val (subject, _) = lease()
        assertTrue(subject.start(0L))
        assertEquals(300_000L, subject.snapshot(0L).hardExpiresAtEpochMillis)
        for (t in 10_000L..290_000L step 10_000L) {
            assertNull(subject.onInteraction(t))
        }
        assertEquals(DesktopScreenLeaseCloseReason.HARD_EXPIRY, subject.check(300_000L))
    }

    @Test
    fun `only one frame in flight at a time`() {
        val (subject, _) = lease()
        assertTrue(subject.start(0L))
        assertTrue(subject.beginFrame(0L))
        assertFalse(subject.beginFrame(100L))
        assertFalse(subject.beginFrame(600L))
        assertTrue(subject.endFrame(DesktopScreenFrameDecision.ACCEPT))
        assertFalse("endFrame without in-flight frame", subject.endFrame())
        assertNotNull(subject.beginFrame(600L))
        assertEquals(1, subject.snapshot(600L).framesAccepted)
    }

    @Test
    fun `frame rate limited to default 2 fps and hard cap 5 fps`() {
        val (default, _) = lease()
        assertTrue(default.start(0L))
        assertTrue(default.beginFrame(0L))
        default.endFrame()
        // Frame interval is measured from the frame request, not its completion.
        assertEquals(400L, default.millisUntilNextFrame(100L))
        assertFalse(default.beginFrame(499L))
        assertTrue(default.beginFrame(500L))
        default.endFrame()

        val (fast, _) = lease(DesktopScreenBudget(fps = DESKTOP_SCREEN_MAX_FPS))
        assertTrue(fast.start(0L))
        assertTrue(fast.beginFrame(0L))
        fast.endFrame()
        assertEquals(200L, fast.millisUntilNextFrame(0L))
        assertFalse(fast.beginFrame(199L))
        assertTrue(fast.beginFrame(200L))
    }

    @Test
    fun `background disconnect and capability loss close the lease`() {
        val (background, foreground) = lease()
        assertTrue(background.start(0L))
        foreground.value = false
        assertEquals(DesktopScreenLeaseCloseReason.BACKGROUND, background.check(1L))
        assertFalse(background.start(2L))

        val (disconnected, _) = lease()
        assertTrue(disconnected.start(0L))
        assertEquals(DesktopScreenLeaseCloseReason.DISCONNECT, disconnected.onDisconnect(1L))
        assertNull(disconnected.onDisconnect(2L))

        val (capabilityLost, _) = lease()
        assertTrue(capabilityLost.start(0L))
        assertEquals(
            DesktopScreenLeaseCloseReason.CAPABILITY_UNAVAILABLE,
            capabilityLost.onCapabilityUnavailable(1L),
        )
    }

    @Test
    fun `budget clamps requests into non-negotiable caps`() {
        val budget = DesktopScreenBudget.clamped(
            maxEdgePx = 4_000,
            maxFrameBytes = 10_000_000,
            quality = 100,
            fps = 60,
        )
        assertEquals(DESKTOP_SCREEN_MAX_EDGE_PX, budget.maxEdgePx)
        assertEquals(DESKTOP_SCREEN_MAX_FRAME_BYTES, budget.maxFrameBytes)
        assertEquals(DESKTOP_SCREEN_MAX_QUALITY, budget.quality)
        assertEquals(DESKTOP_SCREEN_MAX_FPS, budget.fps)
        assertEquals(DESKTOP_SCREEN_DEFAULT_MAX_EDGE_PX, DesktopScreenBudget().maxEdgePx)
        assertEquals(DESKTOP_SCREEN_DEFAULT_QUALITY, DesktopScreenBudget().quality)
        assertEquals(DESKTOP_SCREEN_DEFAULT_FPS, DesktopScreenBudget().fps)
        assertEquals(500L, DesktopScreenBudget().frameIntervalMillis)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `budget rejects out-of-range quality`() {
        DesktopScreenBudget(quality = 64)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `budget rejects out-of-range edge`() {
        DesktopScreenBudget(maxEdgePx = 1281)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `budget rejects frame size above 250 KB`() {
        DesktopScreenBudget(maxFrameBytes = DESKTOP_SCREEN_MAX_FRAME_BYTES + 1)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `budget rejects fps above hard cap`() {
        DesktopScreenBudget(fps = 6)
    }

    @Test
    fun `frame acceptance enforces dimensions edge and byte budget`() {
        val budget = DesktopScreenBudget()
        val good = DesktopScreenFrameMeta(width = 960, height = 600, byteCount = 120_000, capturedAtEpochMillis = 1_000L)
        assertEquals(DesktopScreenFrameDecision.ACCEPT, checkDesktopScreenFrame(good, budget, now = 1_000L))
        assertEquals(
            DesktopScreenFrameDecision.INVALID_DIMENSIONS,
            checkDesktopScreenFrame(good.copy(width = 0), budget),
        )
        assertEquals(
            DesktopScreenFrameDecision.INVALID_DIMENSIONS,
            checkDesktopScreenFrame(good.copy(byteCount = 0), budget),
        )
        assertEquals(
            DesktopScreenFrameDecision.DIMENSIONS_EXCEED_EDGE,
            checkDesktopScreenFrame(good.copy(width = 1281, height = 720), budget),
        )
        // A frame at the 1280 px hard cap is accepted when the budget allows it.
        assertEquals(
            DesktopScreenFrameDecision.ACCEPT,
            checkDesktopScreenFrame(
                good.copy(width = 1280, height = 720),
                DesktopScreenBudget(maxEdgePx = DESKTOP_SCREEN_MAX_EDGE_PX),
            ),
        )
        assertEquals(
            DesktopScreenFrameDecision.TOO_LARGE,
            checkDesktopScreenFrame(good.copy(byteCount = DESKTOP_SCREEN_MAX_FRAME_BYTES + 1), budget),
        )
        assertEquals(
            DesktopScreenFrameDecision.ERROR,
            checkDesktopScreenFrame(good.copy(capturedAtEpochMillis = 2_000L), budget, now = 1_000L),
        )
        assertEquals(
            DesktopScreenFrameDecision.ERROR,
            checkDesktopScreenFrame(good.copy(capturedAtEpochMillis = 1_000L), budget, now = 40_000L),
        )
    }

    @Test
    fun `dropped frames are counted separately from accepted frames`() {
        val (subject, _) = lease()
        assertTrue(subject.start(0L))
        assertTrue(subject.beginFrame(0L))
        subject.endFrame(DesktopScreenFrameDecision.ACCEPT)
        assertTrue(subject.beginFrame(500L))
        subject.endFrame(DesktopScreenFrameDecision.TOO_LARGE)
        assertEquals(1, subject.snapshot(500L).framesAccepted)
        assertEquals(1, subject.snapshot(500L).framesDropped)
    }
}
