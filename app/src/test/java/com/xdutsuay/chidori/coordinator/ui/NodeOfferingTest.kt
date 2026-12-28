package com.xdutsuay.chidori.coordinator.ui

import com.xdutsuay.chidori.coordinator.model.InstanceId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M7 coverage: node offering is a per-desktop map. Toggling one desktop only
 * registers/unregisters that desktop (or the one it replaces); a desktop that
 * isn't toggled keeps its entry, so leaving a detail screen unregisters
 * nothing.
 */
class NodeOfferingTest {

    private val a = InstanceId("desktop-a")
    private val b = InstanceId("desktop-b")

    @Test
    fun `enabling one desktop registers only it`() {
        val toggle = toggleNodeOffering(emptyMap(), a, true)

        assertEquals(a, toggle.register)
        assertTrue(toggle.unregister.isEmpty())
        assertEquals(mapOf(a to true), toggle.next)
        assertEquals(a, offeringDesktop(toggle.next))
    }

    @Test
    fun `enabling another desktop replaces the offering one`() {
        val toggle = toggleNodeOffering(mapOf(a to true), b, true)

        assertEquals(b, toggle.register)
        assertEquals(listOf(a), toggle.unregister)
        assertEquals(mapOf(b to true), toggle.next)
        assertEquals(b, offeringDesktop(toggle.next))
    }

    @Test
    fun `disabling one desktop unregisters that desktop only`() {
        val toggle = toggleNodeOffering(mapOf(a to true), a, false)

        assertNull(toggle.register)
        assertEquals(listOf(a), toggle.unregister)
        assertTrue(toggle.next.isEmpty())
        assertNull(offeringDesktop(toggle.next))
    }

    @Test
    fun `disabling a desktop that is not offering is a no-op`() {
        val toggle = toggleNodeOffering(mapOf(a to true), b, false)

        assertTrue(toggle.isNoOp)
        assertEquals(mapOf(a to true), toggle.next)
    }

    @Test
    fun `enabling the already offering desktop is a no-op`() {
        val toggle = toggleNodeOffering(mapOf(a to true), a, true)

        assertTrue(toggle.isNoOp)
        assertEquals(mapOf(a to true), toggle.next)
    }
}
