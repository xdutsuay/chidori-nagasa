package com.xdutsuay.chidori.coordinator.notifications

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Cancelling needs_you alerts for an unpaired desktop: ids are per run, so
 * the group is the handle. Robolectric covers the Android notification
 * plumbing without a device.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NeedsYouNotificationCancelTest {

    private lateinit var context: Application
    private lateinit var nm: NotificationManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(nm).setNotificationsEnabled(true)
    }

    private fun post(instanceId: String, runId: String) {
        // Same identity/group plumbing as NeedsYouNotification.post, minus the
        // R.string titles (this Robolectric setup has no app resources).
        val identity = needsYouNotificationIdentity(instanceId, runId)
        val notification = NotificationCompat.Builder(context, NeedsYouNotification.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("run $runId")
            .setGroup(identity.groupKey)
            .build()
        NotificationManagerCompat.from(context).notify(identity.notificationId, notification)
    }

    @Test
    fun `cancelForDesktop drops only that desktop's posted alerts`() {
        post("desktop-a", "run-1")
        post("desktop-a", "run-2")
        post("desktop-b", "run-1")
        assertEquals(3, nm.activeNotifications.size)

        NeedsYouNotification.cancelForDesktop(context, "desktop-a")

        val remaining = nm.activeNotifications
        assertEquals(1, remaining.size)
        assertEquals(
            NeedsYouNotification.GROUP_PREFIX + "desktop-b",
            remaining.single().notification.group,
        )
    }

    @Test
    fun `cancelForDesktop is a no-op for a desktop with no alerts`() {
        post("desktop-b", "run-1")

        NeedsYouNotification.cancelForDesktop(context, "desktop-a")

        assertEquals(1, nm.activeNotifications.size)
    }
}
