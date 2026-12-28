package com.xdutsuay.chidori.coordinator.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M5 notification identity: the composite id/request code/group includes the
 * desktop, so two desktops reporting the same run id cannot clobber each
 * other's notification or PendingIntent extras.
 */
class NeedsYouNotificationIdTest {

    @Test
    fun `same run id on two desktops gets distinct ids, request codes and groups`() {
        val a = needsYouNotificationIdentity("desktop-a", "run-1")
        val b = needsYouNotificationIdentity("desktop-b", "run-1")

        assertNotEquals(a.notificationId, b.notificationId)
        assertNotEquals(a.requestCode, b.requestCode)
        assertNotEquals(a.groupKey, b.groupKey)
    }

    @Test
    fun `same desktop and run is stable so a repeat updates in place`() {
        val first = needsYouNotificationIdentity("desktop-a", "run-1")
        val second = needsYouNotificationIdentity("desktop-a", "run-1")

        assertEquals(first, second)
    }

    @Test
    fun `different runs on one desktop stay separate and share the desktop group`() {
        val one = needsYouNotificationIdentity("desktop-a", "run-1")
        val two = needsYouNotificationIdentity("desktop-a", "run-2")

        assertNotEquals(one.notificationId, two.notificationId)
        assertNotEquals(one.requestCode, two.requestCode)
        assertEquals(one.groupKey, two.groupKey)
    }

    @Test
    fun `group is per desktop, not per run`() {
        val group = needsYouNotificationIdentity("desktop-a", "run-1").groupKey

        assertTrue(group.contains("desktop-a"))
        assertEquals("needs_you:desktop-a", group)
    }
}
