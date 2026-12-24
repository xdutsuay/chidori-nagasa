package com.xdutsuay.chidori.coordinator.notifications

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.xdutsuay.chidori.MainActivity
import com.xdutsuay.chidori.R

/**
 * Transient system notification for needs_you run events (KMA-288) —
 * mirrors NodeNotification's channel posture (own channel, no lights/vibrate
 * ceremony) but as one-shot alerts, not an ongoing service notification.
 *
 * The content Intent carries [ACTION_OPEN_NEEDS_YOU] plus instance/run ids so
 * a tap opens the monitor run detail (daily-use deep link), not bare home.
 *
 * Multi-desktop (M5): one channel stays, but identity is composite
 * ([needsYouNotificationIdentity]) and each desktop gets its own group, so
 * two desktops reporting the same run id can neither overwrite each other's
 * notification nor steal each other's PendingIntent extras.
 */
internal object NeedsYouNotification {
    const val CHANNEL_ID = "chidori_needs_you"
    const val NOTIFICATION_ID = 0x4E0D_E002

    /** Per-desktop group prefix: one desktop's alerts stack together. */
    const val GROUP_PREFIX = "needs_you:"

    fun ensureChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.needs_you_notification_channel_name),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = context.getString(R.string.needs_you_notification_channel_description)
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    fun post(
        context: Context,
        instanceId: String,
        displayName: String,
        runId: String,
        reason: String,
    ) {
        // Android 13+ gates notify() behind the runtime POST_NOTIFICATIONS
        // permission; skip rather than crash when the user hasn't granted it
        // (the monitor screen still shows the run's NEEDS_YOU state).
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        ensureChannel(context)
        val identity = needsYouNotificationIdentity(instanceId, runId)
        val launch = Intent(context, MainActivity::class.java).apply {
            action = ACTION_OPEN_NEEDS_YOU
            putExtra(EXTRA_NEEDS_YOU_INSTANCE_ID, instanceId)
            putExtra(EXTRA_NEEDS_YOU_RUN_ID, runId)
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            context, identity.requestCode, launch,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val text = reason.ifBlank { context.getString(R.string.needs_you_notification_default_text) }
        val title = context.getString(R.string.needs_you_notification_title, displayName)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(title)
            .setContentText(context.getString(R.string.needs_you_notification_text, runId, text))
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText(context.getString(R.string.needs_you_notification_text, runId, text)),
            )
            .setSubText(displayName)
            .setGroup(identity.groupKey)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .build()
        NotificationManagerCompat.from(context).notify(identity.notificationId, notification)
    }

    /** Opt-in alert for a completed/failed run; distinct id so it never clobbers a needs_you alert. */
    fun postRunResult(
        context: Context,
        instanceId: String,
        displayName: String,
        event: RunResultEvent,
    ) {
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        ensureChannel(context)
        val identity = needsYouNotificationIdentity(instanceId, "${event.runId}:result")
        val launch = Intent(context, MainActivity::class.java).apply {
            action = ACTION_OPEN_NEEDS_YOU
            putExtra(EXTRA_NEEDS_YOU_INSTANCE_ID, instanceId)
            putExtra(EXTRA_NEEDS_YOU_RUN_ID, event.runId)
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            context, identity.requestCode, launch,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val titleRes = when (event.kind) {
            RunResultKind.COMPLETED -> R.string.companion_run_result_completed_title
            RunResultKind.FAILED -> R.string.companion_run_result_failed_title
        }
        val title = context.getString(titleRes, displayName)
        val body = event.reason.ifBlank { event.runId }
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setSubText(displayName)
            .setGroup(identity.groupKey)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .build()
        NotificationManagerCompat.from(context).notify(identity.notificationId, notification)
    }

    /**
     * Drops every posted needs_you alert for a desktop that was just
     * unpaired. Notification ids are per run, so the group is the only
     * durable handle; reading active notifications also covers alerts posted
     * before the process restarted.
     */
    fun cancelForDesktop(context: Context, instanceId: String) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val group = GROUP_PREFIX + instanceId
        nm.activeNotifications
            .filter { it.notification.group == group }
            .forEach { nm.cancel(it.id) }
    }
}

/**
 * Stable, per-desktop identity for a needs_you notification. Pure so the
 * collision rules (same run id on two desktops, same run twice on one) are
 * unit-testable without Android.
 */
internal data class NeedsYouNotificationIdentity(
    val notificationId: Int,
    val requestCode: Int,
    val groupKey: String,
)

internal fun needsYouNotificationIdentity(
    instanceId: String,
    runId: String,
): NeedsYouNotificationIdentity {
    // Composite of both ids: the instance part is what stops desktop B from
    // clobbering desktop A's notification for the same run id.
    val composite = instanceId.hashCode() xor runId.hashCode()
    return NeedsYouNotificationIdentity(
        notificationId = NeedsYouNotification.NOTIFICATION_ID xor composite,
        requestCode = composite,
        groupKey = NeedsYouNotification.GROUP_PREFIX + instanceId,
    )
}
