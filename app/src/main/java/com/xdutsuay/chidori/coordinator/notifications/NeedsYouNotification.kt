package com.xdutsuay.chidori.coordinator.notifications

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.xdutsuay.chidori.R

/**
 * Transient system notification for needs_you run events (KMA-288) —
 * mirrors NodeNotification's channel posture (own channel, no lights/vibrate
 * ceremony) but as one-shot alerts, not an ongoing service notification.
 *
 * The content Intent carries [ACTION_OPEN_NEEDS_YOU] plus instance/run ids so
 * a tap opens the monitor run detail (daily-use deep link), not bare home.
 * Both needs_you and opt-in completed/failed alerts carry two quick actions
 * (F2): "Open run" (same deep link, distinct request code) and "Copy run ID"
 * (non-exported receiver → clipboard + dismiss). No blind gate Approve/Reject.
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

    /**
     * All user-facing text; [Texts.from] reads string resources, while build
     * functions accept fake texts so Robolectric tests (no app resources) can
     * still verify channel/action plumbing.
     */
    data class Texts(
        val channelName: String,
        val channelDescription: String,
        val needsYouTitle: (displayName: String) -> String,
        val needsYouText: (runId: String, reason: String) -> String,
        val defaultReason: String,
        val runResultTitle: (kind: RunResultKind, displayName: String) -> String,
        val openRun: String,
        val copyRunId: String,
    ) {
        companion object {
            fun from(context: Context) = Texts(
                channelName = context.getString(R.string.needs_you_notification_channel_name),
                channelDescription = context.getString(
                    R.string.needs_you_notification_channel_description,
                ),
                needsYouTitle = { context.getString(R.string.needs_you_notification_title, it) },
                needsYouText = { runId, reason ->
                    context.getString(R.string.needs_you_notification_text, runId, reason)
                },
                defaultReason = context.getString(R.string.needs_you_notification_default_text),
                runResultTitle = { kind, displayName ->
                    val titleRes = when (kind) {
                        RunResultKind.COMPLETED -> R.string.companion_run_result_completed_title
                        RunResultKind.FAILED -> R.string.companion_run_result_failed_title
                    }
                    context.getString(titleRes, displayName)
                },
                openRun = context.getString(R.string.needs_you_notification_action_open_run),
                copyRunId = context.getString(R.string.needs_you_notification_action_copy_run_id),
            )
        }
    }

    fun ensureChannel(context: Context, texts: Texts = Texts.from(context)) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            texts.channelName,
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = texts.channelDescription
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun canPost(context: Context): Boolean {
        // Android 13+ gates notify() behind the runtime POST_NOTIFICATIONS
        // permission; skip rather than crash when the user hasn't granted it
        // (the monitor screen still shows the run's NEEDS_YOU state).
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun post(
        context: Context,
        instanceId: String,
        displayName: String,
        runId: String,
        reason: String,
    ) {
        if (!canPost(context)) return
        val texts = Texts.from(context)
        ensureChannel(context, texts)
        val identity = needsYouNotificationIdentity(instanceId, runId)
        NotificationManagerCompat.from(context).notify(
            identity.notificationId,
            build(context, instanceId, displayName, runId, reason, texts),
        )
    }

    fun build(
        context: Context,
        instanceId: String,
        displayName: String,
        runId: String,
        reason: String,
        texts: Texts = Texts.from(context),
    ): Notification {
        val identity = needsYouNotificationIdentity(instanceId, runId)
        val text = reason.ifBlank { texts.defaultReason }
        val body = texts.needsYouText(runId, text)
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(texts.needsYouTitle(displayName))
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setSubText(displayName)
            .setGroup(identity.groupKey)
            .setContentIntent(
                needsYouContentPendingIntent(context, identity, instanceId, runId),
            )
            .addQuickActions(context, identity, instanceId, runId, texts)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .build()
    }

    /** Opt-in alert for a completed/failed run; distinct id so it never clobbers a needs_you alert. */
    fun postRunResult(
        context: Context,
        instanceId: String,
        displayName: String,
        event: RunResultEvent,
    ) {
        if (!canPost(context)) return
        val texts = Texts.from(context)
        ensureChannel(context, texts)
        val identity = needsYouNotificationIdentity(instanceId, "${event.runId}:result")
        NotificationManagerCompat.from(context).notify(
            identity.notificationId,
            buildRunResult(context, instanceId, displayName, event, texts),
        )
    }

    fun buildRunResult(
        context: Context,
        instanceId: String,
        displayName: String,
        event: RunResultEvent,
        texts: Texts = Texts.from(context),
    ): Notification {
        // The ":result" suffix keeps this identity distinct from a needs_you
        // alert for the same run, but the deep link still carries the raw runId.
        val identity = needsYouNotificationIdentity(instanceId, "${event.runId}:result")
        val body = event.reason.ifBlank { event.runId }
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(texts.runResultTitle(event.kind, displayName))
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setSubText(displayName)
            .setGroup(identity.groupKey)
            .setContentIntent(
                needsYouContentPendingIntent(context, identity, instanceId, event.runId),
            )
            .addQuickActions(context, identity, instanceId, event.runId, texts)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .build()
    }

    private fun NotificationCompat.Builder.addQuickActions(
        context: Context,
        identity: NeedsYouNotificationIdentity,
        instanceId: String,
        runId: String,
        texts: Texts,
    ): NotificationCompat.Builder {
        val openSpec = needsYouActionSpec(
            NeedsYouQuickAction.OPEN_RUN,
            identity,
            instanceId,
            runId,
        )
        val copySpec = needsYouActionSpec(
            NeedsYouQuickAction.COPY_RUN_ID,
            identity,
            instanceId,
            runId,
        )
        return addAction(
            NotificationCompat.Action.Builder(
                0,
                texts.openRun,
                needsYouOpenRunPendingIntent(context, openSpec),
            ).build(),
        ).addAction(
            NotificationCompat.Action.Builder(
                0,
                texts.copyRunId,
                needsYouCopyRunIdPendingIntent(context, copySpec),
            ).build(),
        )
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
