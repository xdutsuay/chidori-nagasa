package com.xdutsuay.chidori.coordinator.notifications

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/**
 * F2 Android plumbing for needs-you / run-result notification quick actions.
 * Robolectric here has no app resources, so all user-facing text is stubbed
 * through [NeedsYouNotification.Texts] and [NeedsYouNotificationActionReceiver.Texts].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NeedsYouNotificationActionsRobolectricTest {

    private lateinit var context: Application
    private lateinit var nm: NotificationManager
    private lateinit var clipboard: ClipboardManager

    private val texts = NeedsYouNotification.Texts(
        channelName = "Fake channel",
        channelDescription = "Fake channel description",
        needsYouTitle = { "Needs you · $it" },
        needsYouText = { runId, reason -> "Run $runId needs you: $reason" },
        defaultReason = "blocked",
        runResultTitle = { kind, name -> "$name · $kind" },
        openRun = "Fake Open run",
        copyRunId = "Fake Copy run ID",
    )

    private val receiverTexts = NeedsYouNotificationActionReceiver.Texts(
        clipLabel = "Fake Run ID",
        copiedMessage = "Fake Run ID copied",
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        clipboard = context.getSystemService(ClipboardManager::class.java)
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(nm).setNotificationsEnabled(true)
        clipboard.clearPrimaryClip()
        ShadowToast.reset()
    }

    private fun Notification.action(label: String): Notification.Action =
        actions.single { it.title.toString() == label }

    private fun postAlert(instanceId: String, runId: String): Notification {
        val identity = needsYouNotificationIdentity(instanceId, runId)
        val notification = NotificationCompat.Builder(context, NeedsYouNotification.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("run $runId")
            .setGroup(identity.groupKey)
            .build()
        NotificationManagerCompat.from(context).notify(identity.notificationId, notification)
        return notification
    }

    @Test
    fun `needs_you notification has Open run and Copy run ID actions and no gate action`() {
        val n = NeedsYouNotification.build(context, "desktop-a", "Desk A", "run-1", "", texts)

        assertEquals(2, n.actions.size)
        assertEquals("Fake Open run", n.actions[0].title.toString())
        assertEquals("Fake Copy run ID", n.actions[1].title.toString())
        assertFalse(n.actions.any { it.title.toString().contains("Approve", ignoreCase = true) })
        assertFalse(n.actions.any { it.title.toString().contains("Reject", ignoreCase = true) })
    }

    @Test
    fun `needs_you action intents are immutable with distinct request codes and exact extras`() {
        val identity = needsYouNotificationIdentity("desktop-a", "run-1")
        val codes = needsYouActionRequestCodes(identity)
        val n = NeedsYouNotification.build(context, "desktop-a", "Desk A", "run-1", "", texts)
        val content = shadowOf(n.contentIntent!!)
        val open = shadowOf(n.action("Fake Open run").actionIntent!!)
        val copy = shadowOf(n.action("Fake Copy run ID").actionIntent!!)

        assertEquals(codes.content, content.requestCode)
        assertEquals(codes.openRun, open.requestCode)
        assertEquals(codes.copyRunId, copy.requestCode)
        assertEquals(3, setOf(codes.content, codes.openRun, codes.copyRunId).size)

        assertTrue(content.isActivity)
        assertTrue(open.isActivity)
        assertTrue(copy.isBroadcast)
        assertTrue(content.isImmutable)
        assertTrue(open.isImmutable)
        assertTrue(copy.isImmutable)
        assertEquals(
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            content.flags and (PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
        )

        assertEquals(ACTION_OPEN_NEEDS_YOU, content.savedIntent.action)
        assertEquals("desktop-a", content.savedIntent.getStringExtra(EXTRA_NEEDS_YOU_INSTANCE_ID))
        assertEquals("run-1", content.savedIntent.getStringExtra(EXTRA_NEEDS_YOU_RUN_ID))

        assertEquals(ACTION_OPEN_NEEDS_YOU, open.savedIntent.action)
        assertEquals("desktop-a", open.savedIntent.getStringExtra(EXTRA_NEEDS_YOU_INSTANCE_ID))
        assertEquals("run-1", open.savedIntent.getStringExtra(EXTRA_NEEDS_YOU_RUN_ID))
        assertNotEquals(n.contentIntent, n.action("Fake Open run").actionIntent)

        assertEquals(ACTION_COPY_NEEDS_YOU_RUN_ID, copy.savedIntent.action)
        assertEquals(
            ComponentName(context, NeedsYouNotificationActionReceiver::class.java),
            copy.savedIntent.component,
        )
        assertEquals("desktop-a", copy.savedIntent.getStringExtra(EXTRA_NEEDS_YOU_INSTANCE_ID))
        assertEquals("run-1", copy.savedIntent.getStringExtra(EXTRA_NEEDS_YOU_RUN_ID))
        assertEquals(
            identity.notificationId,
            copy.savedIntent.getIntExtra(EXTRA_NEEDS_YOU_NOTIFICATION_ID, -1),
        )
        assertNotEquals(n.contentIntent, n.action("Fake Copy run ID").actionIntent)
    }

    @Test
    fun `run result notification has both quick actions with raw run id deep link`() {
        val event = RunResultEvent("run-1", "done", RunResultKind.COMPLETED)
        val resultIdentity = needsYouNotificationIdentity("desktop-a", "run-1:result")
        val codes = needsYouActionRequestCodes(resultIdentity)
        val n = NeedsYouNotification.buildRunResult(
            context, "desktop-a", "Desk A", event, texts,
        )

        assertEquals(2, n.actions.size)
        assertEquals("Fake Open run", n.actions[0].title.toString())
        assertEquals("Fake Copy run ID", n.actions[1].title.toString())

        val content = shadowOf(n.contentIntent!!)
        val open = shadowOf(n.action("Fake Open run").actionIntent!!)
        val copy = shadowOf(n.action("Fake Copy run ID").actionIntent!!)
        assertEquals(codes.content, content.requestCode)
        assertEquals(codes.openRun, open.requestCode)
        assertEquals(codes.copyRunId, copy.requestCode)
        assertEquals("run-1", content.savedIntent.getStringExtra(EXTRA_NEEDS_YOU_RUN_ID))
        assertEquals("run-1", open.savedIntent.getStringExtra(EXTRA_NEEDS_YOU_RUN_ID))
        assertEquals("run-1", copy.savedIntent.getStringExtra(EXTRA_NEEDS_YOU_RUN_ID))
        assertEquals(
            resultIdentity.notificationId,
            copy.savedIntent.getIntExtra(EXTRA_NEEDS_YOU_NOTIFICATION_ID, -1),
        )
    }

    @Test
    fun `same run id on two desktops produces distinct action intents and extras`() {
        val a = NeedsYouNotification.build(context, "desktop-a", "A", "run-1", "", texts)
        val b = NeedsYouNotification.build(context, "desktop-b", "B", "run-1", "", texts)

        val aOpen = shadowOf(a.action("Fake Open run").actionIntent!!)
        val bOpen = shadowOf(b.action("Fake Open run").actionIntent!!)
        val aCopy = shadowOf(a.action("Fake Copy run ID").actionIntent!!)
        val bCopy = shadowOf(b.action("Fake Copy run ID").actionIntent!!)

        assertNotEquals(aOpen.requestCode, bOpen.requestCode)
        assertNotEquals(aCopy.requestCode, bCopy.requestCode)
        assertEquals("desktop-a", aOpen.savedIntent.getStringExtra(EXTRA_NEEDS_YOU_INSTANCE_ID))
        assertEquals("desktop-b", bOpen.savedIntent.getStringExtra(EXTRA_NEEDS_YOU_INSTANCE_ID))
        assertNotEquals(
            aCopy.savedIntent.getIntExtra(EXTRA_NEEDS_YOU_NOTIFICATION_ID, -1),
            bCopy.savedIntent.getIntExtra(EXTRA_NEEDS_YOU_NOTIFICATION_ID, -1),
        )
        assertNotEquals(a.contentIntent, b.contentIntent)
    }

    @Test
    fun `copy action copies run id to clipboard, shows toast and cancels only its notification`() {
        postAlert("desktop-a", "run-1")
        postAlert("desktop-b", "run-1")
        assertEquals(2, nm.activeNotifications.size)
        val n = NeedsYouNotification.build(context, "desktop-a", "A", "run-1", "", texts)
        val copyIntent = shadowOf(n.action("Fake Copy run ID").actionIntent!!).savedIntent

        val handled = NeedsYouNotificationActionReceiver.handle(context, copyIntent, receiverTexts)

        assertTrue(handled)
        val clip = clipboard.primaryClip
        assertNotNull(clip)
        assertEquals("run-1", clip!!.getItemAt(0).text.toString())
        assertEquals("Fake Run ID", clipboard.primaryClipDescription?.label?.toString())
        assertEquals("Fake Run ID copied", ShadowToast.getTextOfLatestToast())
        assertEquals(1, ShadowToast.shownToastCount())
        assertEquals(1, nm.activeNotifications.size)
        assertEquals(
            NeedsYouNotification.GROUP_PREFIX + "desktop-b",
            nm.activeNotifications.single().notification.group,
        )
    }

    @Test
    fun `copy action on run result notification cancels only that result alert`() {
        val event = RunResultEvent("run-1", "done", RunResultKind.FAILED)
        val resultIdentity = needsYouNotificationIdentity("desktop-a", "run-1:result")
        NotificationManagerCompat.from(context).notify(
            resultIdentity.notificationId,
            NotificationCompat.Builder(context, NeedsYouNotification.CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setGroup(resultIdentity.groupKey)
                .build(),
        )
        postAlert("desktop-a", "run-1")
        val n = NeedsYouNotification.buildRunResult(context, "desktop-a", "A", event, texts)
        val copyIntent = shadowOf(n.action("Fake Copy run ID").actionIntent!!).savedIntent

        assertTrue(NeedsYouNotificationActionReceiver.handle(context, copyIntent, receiverTexts))

        assertEquals("run-1", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        assertEquals(1, nm.activeNotifications.size)
        assertEquals(
            needsYouNotificationIdentity("desktop-a", "run-1").notificationId,
            nm.activeNotifications.single().id,
        )
    }

    @Test
    fun `receiver ignores other actions and blank run ids without touching clipboard or alerts`() {
        postAlert("desktop-a", "run-1")
        val sentinel = ClipData.newPlainText("sentinel", "keep-me")
        clipboard.setPrimaryClip(sentinel)

        val wrongAction = Intent(ACTION_COPY_NEEDS_YOU_RUN_ID).putExtra(
            EXTRA_NEEDS_YOU_RUN_ID, "run-1",
        ).apply { action = "com.xdutsuay.chidori.nagasa.action.SOMETHING_ELSE" }
        val blankRunId = Intent(ACTION_COPY_NEEDS_YOU_RUN_ID).putExtra(EXTRA_NEEDS_YOU_RUN_ID, "  ")
        val noIntent = null

        assertFalse(NeedsYouNotificationActionReceiver.handle(context, noIntent, receiverTexts))
        assertFalse(NeedsYouNotificationActionReceiver.handle(context, wrongAction, receiverTexts))
        assertFalse(NeedsYouNotificationActionReceiver.handle(context, blankRunId, receiverTexts))
        assertEquals(0, ShadowToast.shownToastCount())
        assertEquals(1, nm.activeNotifications.size)
        assertEquals("keep-me", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
    }

    @Test
    fun `receiver still copies when notification id extra is absent`() {
        val intent = Intent(ACTION_COPY_NEEDS_YOU_RUN_ID)
            .putExtra(EXTRA_NEEDS_YOU_RUN_ID, "run-42")

        assertTrue(NeedsYouNotificationActionReceiver.handle(context, intent, receiverTexts))

        assertEquals("run-42", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        assertEquals("Fake Run ID copied", ShadowToast.getTextOfLatestToast())
    }
}
