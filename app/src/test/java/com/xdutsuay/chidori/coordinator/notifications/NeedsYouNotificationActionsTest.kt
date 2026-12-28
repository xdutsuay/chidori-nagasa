package com.xdutsuay.chidori.coordinator.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F2 pure contract for notification quick actions: request codes and extras
 * must stay isolated between content tap, "Open run" and "Copy run ID", even
 * when two desktops report the very same run id. No Android / Robolectric.
 */
class NeedsYouNotificationActionsTest {

    private val identityA = needsYouNotificationIdentity("desktop-a", "run-1")
    private val identityB = needsYouNotificationIdentity("desktop-b", "run-1")
    private val resultIdentityA = needsYouNotificationIdentity("desktop-a", "run-1:result")

    @Test
    fun `content, open run and copy run id request codes are distinct for one notification`() {
        val codes = needsYouActionRequestCodes(identityA)

        assertNotEquals(codes.content, codes.openRun)
        assertNotEquals(codes.content, codes.copyRunId)
        assertNotEquals(codes.openRun, codes.copyRunId)
        assertTrue(setOf(codes.content, codes.openRun, codes.copyRunId).size == 3)
    }

    @Test
    fun `three request code families never collide across two desktops with the same run id`() {
        val codesA = needsYouActionRequestCodes(identityA)
        val codesB = needsYouActionRequestCodes(identityB)
        val all = listOf(
            codesA.content, codesA.openRun, codesA.copyRunId,
            codesB.content, codesB.openRun, codesB.copyRunId,
        )

        assertEquals(6, all.toSet().size)
    }

    @Test
    fun `needs_you and run result notifications for the same run have distinct codes`() {
        val codesNeedsYou = needsYouActionRequestCodes(identityA)
        val codesResult = needsYouActionRequestCodes(resultIdentityA)
        val all = listOf(
            codesNeedsYou.content, codesNeedsYou.openRun, codesNeedsYou.copyRunId,
            codesResult.content, codesResult.openRun, codesResult.copyRunId,
        )

        assertEquals(6, all.toSet().size)
        assertNotEquals(identityA.notificationId, resultIdentityA.notificationId)
    }

    @Test
    fun `open run spec reuses the deep link action and extras with distinct request code`() {
        val spec = needsYouActionSpec(
            NeedsYouQuickAction.OPEN_RUN,
            identityA,
            "desktop-a",
            "run-1",
        )

        assertEquals(ACTION_OPEN_NEEDS_YOU, spec.action)
        assertEquals(needsYouActionRequestCodes(identityA).openRun, spec.requestCode)
        assertEquals(
            mapOf(
                EXTRA_NEEDS_YOU_INSTANCE_ID to "desktop-a",
                EXTRA_NEEDS_YOU_RUN_ID to "run-1",
            ),
            spec.extras,
        )
        assertEquals(parseNeedsYouDeepLink(spec.action, "desktop-a", "run-1"),
            NeedsYouDeepLink("desktop-a", "run-1"))
    }

    @Test
    fun `copy run id spec carries run id and notification id for targeted dismissal`() {
        val spec = needsYouActionSpec(
            NeedsYouQuickAction.COPY_RUN_ID,
            identityA,
            "desktop-a",
            "run-1",
        )

        assertEquals(ACTION_COPY_NEEDS_YOU_RUN_ID, spec.action)
        assertEquals(needsYouActionRequestCodes(identityA).copyRunId, spec.requestCode)
        assertEquals(
            mapOf(
                EXTRA_NEEDS_YOU_INSTANCE_ID to "desktop-a",
                EXTRA_NEEDS_YOU_RUN_ID to "run-1",
                EXTRA_NEEDS_YOU_NOTIFICATION_ID to identityA.notificationId,
            ),
            spec.extras,
        )
        assertNotEquals(ACTION_OPEN_NEEDS_YOU, spec.action)
    }

    @Test
    fun `same run id on two desktops yields isolated extras and notification ids`() {
        val openA = needsYouActionSpec(NeedsYouQuickAction.OPEN_RUN, identityA, "desktop-a", "run-1")
        val openB = needsYouActionSpec(NeedsYouQuickAction.OPEN_RUN, identityB, "desktop-b", "run-1")
        val copyA = needsYouActionSpec(NeedsYouQuickAction.COPY_RUN_ID, identityA, "desktop-a", "run-1")
        val copyB = needsYouActionSpec(NeedsYouQuickAction.COPY_RUN_ID, identityB, "desktop-b", "run-1")

        assertEquals("desktop-a", openA.extras[EXTRA_NEEDS_YOU_INSTANCE_ID])
        assertEquals("desktop-b", openB.extras[EXTRA_NEEDS_YOU_INSTANCE_ID])
        assertNotEquals(openA.requestCode, openB.requestCode)
        assertNotEquals(copyA.requestCode, copyB.requestCode)
        assertNotEquals(copyA.extras[EXTRA_NEEDS_YOU_NOTIFICATION_ID],
            copyB.extras[EXTRA_NEEDS_YOU_NOTIFICATION_ID])
    }

    @Test
    fun `run result copy action targets the result notification and raw run id`() {
        val open = needsYouActionSpec(NeedsYouQuickAction.OPEN_RUN, resultIdentityA, "desktop-a", "run-1")
        val copy = needsYouActionSpec(NeedsYouQuickAction.COPY_RUN_ID, resultIdentityA, "desktop-a", "run-1")

        assertEquals("run-1", open.extras[EXTRA_NEEDS_YOU_RUN_ID])
        assertEquals("run-1", copy.extras[EXTRA_NEEDS_YOU_RUN_ID])
        assertEquals(resultIdentityA.notificationId, copy.extras[EXTRA_NEEDS_YOU_NOTIFICATION_ID])
        assertNotEquals(identityA.notificationId, copy.extras[EXTRA_NEEDS_YOU_NOTIFICATION_ID])
    }
}
