package com.xdutsuay.chidori.coordinator.media

import com.xdutsuay.chidori.coordinator.model.ProtocolOffer
import com.xdutsuay.chidori.coordinator.model.ProtocolVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure capability gate against the existing ProtocolOffer (no /screen/frame calls). */
class DesktopScreenCapabilityTest {

    private val v120 = ProtocolVersion("1.2.0")
    private val v130 = ProtocolVersion("1.3.0")
    private val v140 = ProtocolVersion("1.4.0")
    private val v200 = ProtocolVersion("2.0.0")

    @Test
    fun `no offer means unknown and never permits a frame request`() {
        assertEquals(DesktopScreenCapability.UNKNOWN, desktopScreenCapability(null))
        assertFalse(canRequestDesktopScreenFrame(DesktopScreenCapability.UNKNOWN, true, true))
    }

    @Test
    fun `1 2 0 desktop requires desktop update so no 404 storm occurs`() {
        val offer = ProtocolOffer(recommended = v120, supported = listOf(v120))
        assertEquals(DesktopScreenCapability.REQUIRES_DESKTOP_UPDATE, desktopScreenCapability(offer))
        assertFalse(canRequestDesktopScreenFrame(desktopScreenCapability(offer), true, true))

        val legacyOffer = ProtocolOffer(recommended = v120)
        assertEquals(DesktopScreenCapability.REQUIRES_DESKTOP_UPDATE, desktopScreenCapability(legacyOffer))
        assertEquals(DesktopScreenCapability.REQUIRES_DESKTOP_UPDATE, desktopScreenCapability(
            ProtocolOffer(recommended = ProtocolVersion("1.1.0"), supported = listOf(ProtocolVersion("1.1.0"))),
        ))
    }

    @Test
    fun `1 3 0 desktop with compatible version enables the gate`() {
        val offer = ProtocolOffer(recommended = v130, supported = listOf(v120, v130))
        assertEquals(DesktopScreenCapability.SUPPORTED, desktopScreenCapability(offer))
        assertTrue(canRequestDesktopScreenFrame(desktopScreenCapability(offer), true, true))
        assertFalse("background gate", canRequestDesktopScreenFrame(desktopScreenCapability(offer), false, true))
        assertFalse("lease gate", canRequestDesktopScreenFrame(desktopScreenCapability(offer), true, false))
    }

    @Test
    fun `1 3 0 recommended without supported degrades gracefully within same major`() {
        val offer = ProtocolOffer(recommended = v130)
        assertEquals(DesktopScreenCapability.SUPPORTED, desktopScreenCapability(offer))
    }

    @Test
    fun `newer minor with backwards compatible supported list is supported`() {
        val offer = ProtocolOffer(recommended = v140, supported = listOf(v120, v140))
        assertEquals(DesktopScreenCapability.SUPPORTED, desktopScreenCapability(offer))
    }

    @Test
    fun `2 0 0 desktop that dropped 1 2 0 requires an app update`() {
        val offer = ProtocolOffer(recommended = v200, supported = listOf(v200))
        assertEquals(DesktopScreenCapability.REQUIRES_APP_UPDATE, desktopScreenCapability(offer))
        assertFalse(canRequestDesktopScreenFrame(desktopScreenCapability(offer), true, true))
    }

    @Test
    fun `malformed versions never claim support`() {
        assertNull(parseDesktopScreenSemver(ProtocolVersion("not-a-version")))
        assertEquals(
            DesktopScreenCapability.REQUIRES_DESKTOP_UPDATE,
            desktopScreenCapability(ProtocolOffer(recommended = ProtocolVersion("garbage"))),
        )
        assertEquals(
            DesktopScreenCapability.UNKNOWN,
            desktopScreenCapability(ProtocolOffer(recommended = v130), minimumVersion = ProtocolVersion("bad")),
        )
    }

    @Test
    fun `semver ordering compares major minor patch`() {
        assertTrue(parseDesktopScreenSemver(v130)!! > parseDesktopScreenSemver(v120)!!)
        assertTrue(parseDesktopScreenSemver(v140)!! > parseDesktopScreenSemver(v130)!!)
        assertTrue(parseDesktopScreenSemver(v200)!! > parseDesktopScreenSemver(v140)!!)
        assertEquals(
            DesktopScreenSemver(1, 3, 0),
            parseDesktopScreenSemver(ProtocolVersion(" 1.3.0 ")),
        )
    }
}
