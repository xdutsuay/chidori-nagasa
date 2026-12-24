package com.xdutsuay.chidori.coordinator.ui

import com.xdutsuay.chidori.coordinator.media.DesktopScreenBudget
import com.xdutsuay.chidori.coordinator.media.DesktopScreenCapability
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Test

/** Pure viewer state helpers and the in-memory frame source fake. */
class DesktopScreenViewerLogicTest {

    @Test
    fun `feature flag keeps viewer hidden until desktop signs off`() {
        assertFalse(DESKTOP_SCREEN_VIEWER_ENABLED)
    }

    @Test
    fun `initial phase reflects capability without calling the frame source`() {
        assertEquals(
            DesktopScreenViewerPhase.START_PROMPT,
            initialDesktopScreenViewerPhase(DesktopScreenCapability.SUPPORTED),
        )
        assertEquals(
            DesktopScreenViewerPhase.REQUIRES_DESKTOP_UPDATE,
            initialDesktopScreenViewerPhase(DesktopScreenCapability.REQUIRES_DESKTOP_UPDATE),
        )
        assertEquals(
            DesktopScreenViewerPhase.REQUIRES_APP_UPDATE,
            initialDesktopScreenViewerPhase(DesktopScreenCapability.REQUIRES_APP_UPDATE),
        )
        assertEquals(
            DesktopScreenViewerPhase.CAPABILITY_UNKNOWN,
            initialDesktopScreenViewerPhase(DesktopScreenCapability.UNKNOWN),
        )
    }

    @Test
    fun `zoom clamp rotation and quarter turn stay bounded`() {
        assertEquals(DESKTOP_SCREEN_MIN_ZOOM, clampDesktopScreenZoom(0.2f))
        assertEquals(DESKTOP_SCREEN_MAX_ZOOM, clampDesktopScreenZoom(99f))
        assertEquals(1.75f, clampDesktopScreenZoom(1.75f))
        assertEquals(0f, normalizeDesktopScreenRotation(-360f))
        assertEquals(270f, normalizeDesktopScreenRotation(-90f))
        assertEquals(90f, rotateDesktopScreenQuarterTurn(0f))
        assertEquals(0f, rotateDesktopScreenQuarterTurn(270f))
        val transformed = applyDesktopScreenTransform(zoom = 1f, rotationDegrees = 0f, zoomChange = 3f, rotationChange = 45f)
        assertEquals(3f, transformed.first)
        assertEquals(45f, transformed.second)
        assertEquals(4f, applyDesktopScreenTransform(4f, 0f, 2f, 0f).first)
    }

    @Test
    fun `frame equality uses JPEG byte contents`() = runTest {
        val budget = DesktopScreenBudget()
        val request = DesktopScreenFrameRequest(budget.maxEdgePx, budget.quality, budget.fps)
        val first = DesktopScreenFrame(byteArrayOf(1, 2, 3), width = 960, height = 600)
        val second = DesktopScreenFrame(byteArrayOf(4, 5), width = 960, height = 600)
        val source = InMemoryDesktopFrameSource(
            frames = listOf(first, second),
            terminalResult = DesktopFrameResult.RequiresDesktopUpdate,
        )
        assertEquals(DesktopFrameResult.Frame(first), source.nextFrame(request))
        assertEquals(DesktopFrameResult.Frame(second), source.nextFrame(request))
        assertSame(DesktopFrameResult.RequiresDesktopUpdate, source.nextFrame(request))
        assertSame(DesktopFrameResult.RequiresDesktopUpdate, source.nextFrame(request))
        source.stop()
        assertEquals(1, source.stopCalls)
        assertEquals(first, DesktopScreenFrame(byteArrayOf(1, 2, 3), 960, 600))
    }
}
