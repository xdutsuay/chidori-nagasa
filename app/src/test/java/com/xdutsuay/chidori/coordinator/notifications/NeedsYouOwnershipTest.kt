package com.xdutsuay.chidori.coordinator.notifications

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Ownership and shared cursor invariants for needs-you hand-off (plan §4.2 rule 9). */
class NeedsYouOwnershipTest {

    @Before
    fun setUp() = NeedsYouBadgeStore.clear()

    @After
    fun tearDown() = NeedsYouBadgeStore.clear()

    @Test
    fun `monitor takes over from badge and only the current owner can release`() {
        val ownership = NeedsYouOwnership()

        assertNull(ownership.claim("a", NeedsYouOwner.BADGE))
        assertEquals(NeedsYouOwner.BADGE, ownership.claim("a", NeedsYouOwner.MONITOR))
        assertTrue(ownership.isMonitorOwned("a"))
        assertFalse(ownership.release("a", NeedsYouOwner.BADGE))
        assertTrue(ownership.release("a", NeedsYouOwner.MONITOR))
        assertNull(ownership.ownerFor("a"))
    }

    @Test
    fun `cursor advances monotonically across owners`() {
        val ownership = NeedsYouOwnership()

        assertTrue(ownership.advanceCursor("a", 12L))
        assertFalse(ownership.advanceCursor("a", 12L))
        assertFalse(ownership.advanceCursor("a", 7L))
        assertTrue(ownership.advanceCursor("a", 30L))
        assertEquals(30L, ownership.cursorFor("a"))
        assertEquals(0L, ownership.cursorFor("b"))
    }

    @Test
    fun `retainOnly drops ownership and cursors for unpaired desktops`() {
        val ownership = NeedsYouOwnership()
        ownership.claim("a", NeedsYouOwner.MONITOR)
        ownership.advanceCursor("a", 5L)
        ownership.claim("b", NeedsYouOwner.BADGE)

        ownership.retainOnly(setOf("b"))

        assertNull(ownership.ownerFor("a"))
        assertEquals(0L, ownership.cursorFor("a"))
        assertEquals(NeedsYouOwner.BADGE, ownership.ownerFor("b"))
    }
}
