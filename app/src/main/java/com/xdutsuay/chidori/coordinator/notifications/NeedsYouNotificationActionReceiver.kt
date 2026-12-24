package com.xdutsuay.chidori.coordinator.notifications

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.core.app.NotificationManagerCompat
import com.xdutsuay.chidori.R

/**
 * Non-exported receiver for the "Copy run ID" quick action on needs-you and
 * opt-in run-result notifications (F2). Read/clipboard only: never calls the
 * desktop and never answers a gate. Reached through the app's own immutable
 * broadcast PendingIntent carrying [EXTRA_NEEDS_YOU_RUN_ID] and
 * [EXTRA_NEEDS_YOU_NOTIFICATION_ID].
 *
 * [handle] is separated from [onReceive] so all user-facing text comes from
 * [Texts] and Robolectric tests (which have no app resources) can exercise the
 * clipboard / toast / cancel behaviour with stub texts.
 */
class NeedsYouNotificationActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        handle(context, intent, Texts.from(context))
    }

    data class Texts(
        val clipLabel: String,
        val copiedMessage: String,
    ) {
        companion object {
            fun from(context: Context) = Texts(
                clipLabel = context.getString(R.string.needs_you_notification_copy_run_id_label),
                copiedMessage = context.getString(R.string.needs_you_notification_run_id_copied),
            )
        }
    }

    companion object {
        /** Returns true when the action was handled (valid action + non-blank run id). */
        fun handle(context: Context, intent: Intent?, texts: Texts): Boolean {
            if (intent?.action != ACTION_COPY_NEEDS_YOU_RUN_ID) return false
            val runId = intent.getStringExtra(EXTRA_NEEDS_YOU_RUN_ID)?.takeUnless { it.isBlank() }
                ?: return false
            val hasNotificationId = intent.hasExtra(EXTRA_NEEDS_YOU_NOTIFICATION_ID)
            val notificationId = intent.getIntExtra(
                EXTRA_NEEDS_YOU_NOTIFICATION_ID,
                INVALID_NEEDS_YOU_NOTIFICATION_ID,
            )
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            val copied = runCatching {
                clipboard?.setPrimaryClip(ClipData.newPlainText(texts.clipLabel, runId))
            }.isSuccess && clipboard != null
            if (copied) {
                Toast.makeText(context, texts.copiedMessage, Toast.LENGTH_SHORT).show()
            }
            if (hasNotificationId) {
                NotificationManagerCompat.from(context).cancel(notificationId)
            }
            return true
        }
    }
}
