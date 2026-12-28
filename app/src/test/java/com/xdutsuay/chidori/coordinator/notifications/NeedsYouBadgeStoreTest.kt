package com.xdutsuay.chidori.coordinator.notifications

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * M5 badge coverage: per-desktop counts aggregate into the app badge, and an
 * unreachable desktop keeps its last known count (stale) instead of vanishing.
 */
class NeedsYouBadgeStoreTest {

    @Before
    fun setUp() = NeedsYouBadgeStore.clear()

    @After
    fun tearDown() = NeedsYouBadgeStore.clear()

    @Test
    fun `per-desktop counts aggregate into the total`() {
        NeedsYouBadgeStore.setCount("desktop-a", 2)
        NeedsYouBadgeStore.setCount("desktop-b", 1)

        assertEquals(2, NeedsYouBadgeStore.countFor("desktop-a"))
        assertEquals(1, NeedsYouBadgeStore.countFor("desktop-b"))
        assertEquals(3, NeedsYouBadgeStore.total.value)
        assertEquals(3, NeedsYouBadgeStore.count.value)
    }

    @Test
    fun `marking a desktop stale keeps its last known count in the total`() {
        NeedsYouBadgeStore.setCount("desktop-a", 2)
        NeedsYouBadgeStore.markStale("desktop-a")

        val entry = NeedsYouBadgeStore.counts.value.getValue("desktop-a")
        assertEquals(2, entry.count)
        assertTrue(entry.stale)
        assertEquals(2, NeedsYouBadgeStore.total.value)
    }

    @Test
    fun `bump adds to one desktop only and clears its stale flag`() {
        NeedsYouBadgeStore.setCount("desktop-a", 1)
        NeedsYouBadgeStore.setCount("desktop-b", 1)
        NeedsYouBadgeStore.markStale("desktop-a")

        NeedsYouBadgeStore.bump("desktop-a", 2)

        assertEquals(3, NeedsYouBadgeStore.countFor("desktop-a"))
        assertFalse(NeedsYouBadgeStore.counts.value.getValue("desktop-a").stale)
        assertEquals(1, NeedsYouBadgeStore.countFor("desktop-b"))
        assertEquals(4, NeedsYouBadgeStore.total.value)
    }

    @Test
    fun `bump for a desktop with no entry starts from zero`() {
        NeedsYouBadgeStore.bump("desktop-a", 1)

        assertEquals(1, NeedsYouBadgeStore.countFor("desktop-a"))
        assertEquals(1, NeedsYouBadgeStore.total.value)
    }

    @Test
    fun `retainOnly drops unpaired desktops from the total`() {
        NeedsYouBadgeStore.setCount("desktop-a", 2)
        NeedsYouBadgeStore.setCount("desktop-b", 3)

        NeedsYouBadgeStore.retainOnly(setOf("desktop-b"))

        assertEquals(0, NeedsYouBadgeStore.countFor("desktop-a"))
        assertEquals(3, NeedsYouBadgeStore.countFor("desktop-b"))
        assertEquals(3, NeedsYouBadgeStore.total.value)
    }

    @Test
    fun `remove discards one unpaired desktop and keeps the rest`() {
        NeedsYouBadgeStore.setCount("desktop-a", 2)
        NeedsYouBadgeStore.setCount("desktop-b", 3)

        NeedsYouBadgeStore.remove("desktop-a")

        assertNull(NeedsYouBadgeStore.counts.value["desktop-a"])
        assertEquals(0, NeedsYouBadgeStore.countFor("desktop-a"))
        assertEquals(3, NeedsYouBadgeStore.countFor("desktop-b"))
        assertEquals(3, NeedsYouBadgeStore.total.value)
    }

    @Test
    fun `negative counts are coerced and clear resets everything`() {
        NeedsYouBadgeStore.setCount("desktop-a", -2)
        assertEquals(0, NeedsYouBadgeStore.countFor("desktop-a"))

        NeedsYouBadgeStore.setCount("desktop-b", 1)
        NeedsYouBadgeStore.clear()

        assertEquals(0, NeedsYouBadgeStore.total.value)
        assertTrue(NeedsYouBadgeStore.counts.value.isEmpty())
    }
}
