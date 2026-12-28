package com.xdutsuay.chidori.coordinator.notifications

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.xdutsuay.chidori.MainActivity

/**
 * F2 quick actions on needs-you and opt-in run-result notifications: "Open run"
 * (existing deep link) and "Copy run ID" (clipboard + dismiss). Both are
 * read/navigation/clipboard only — no one-tap Approve/Reject gate write.
 *
 * Request codes and Intent extras are derived here as pure values so unit tests
 * can prove the content intent, Open run action and Copy run ID action never
 * collide across two desktops reporting the same run id.
 */

/** Intent action for the "Copy run ID" quick action. */
const val ACTION_COPY_NEEDS_YOU_RUN_ID = "com.xdutsuay.chidori.nagasa.action.COPY_NEEDS_YOU_RUN_ID"

/** Posted notification id carried by the Copy action so only that alert is dismissed. */
const val EXTRA_NEEDS_YOU_NOTIFICATION_ID =
    "com.xdutsuay.chidori.nagasa.extra.NEEDS_YOU_NOTIFICATION_ID"

internal const val INVALID_NEEDS_YOU_NOTIFICATION_ID = -1

/** Stride gives each action kind its own residue, so no two kinds share a request code. */
private const val REQUEST_CODE_STRIDE = 31

/** Keeps `(base * 31) + 2` below Int.MAX_VALUE so residues 0/1/2 never wrap. */
private const val REQUEST_CODE_BASE_MASK = 0x03FF_FFFF

internal enum class NeedsYouQuickAction { OPEN_RUN, COPY_RUN_ID }

internal data class NeedsYouActionRequestCodes(
    val content: Int,
    val openRun: Int,
    val copyRunId: Int,
)

/**
 * Derives the three PendingIntent request codes from a notification's stable
 * composite identity. Multiplying by [REQUEST_CODE_STRIDE] and adding 0/1/2
 * keeps content, Open run and Copy run ID distinct both within one desktop and
 * across desktops with different identities.
 */
internal fun needsYouActionRequestCodes(
    identity: NeedsYouNotificationIdentity,
): NeedsYouActionRequestCodes {
    val base = (identity.requestCode and REQUEST_CODE_BASE_MASK) * REQUEST_CODE_STRIDE
    return NeedsYouActionRequestCodes(
        content = base,
        openRun = base + 1,
        copyRunId = base + 2,
    )
}

internal data class NeedsYouActionSpec(
    val action: String,
    val requestCode: Int,
    val extras: Map<String, Any>,
)

/** Pure specification of a quick action's action string, request code and extras. */
internal fun needsYouActionSpec(
    quickAction: NeedsYouQuickAction,
    identity: NeedsYouNotificationIdentity,
    instanceId: String,
    runId: String,
): NeedsYouActionSpec {
    val codes = needsYouActionRequestCodes(identity)
    return when (quickAction) {
        NeedsYouQuickAction.OPEN_RUN -> NeedsYouActionSpec(
            action = ACTION_OPEN_NEEDS_YOU,
            requestCode = codes.openRun,
            extras = mapOf(
                EXTRA_NEEDS_YOU_INSTANCE_ID to instanceId,
                EXTRA_NEEDS_YOU_RUN_ID to runId,
            ),
        )
        NeedsYouQuickAction.COPY_RUN_ID -> NeedsYouActionSpec(
            action = ACTION_COPY_NEEDS_YOU_RUN_ID,
            requestCode = codes.copyRunId,
            extras = mapOf(
                EXTRA_NEEDS_YOU_INSTANCE_ID to instanceId,
                EXTRA_NEEDS_YOU_RUN_ID to runId,
                EXTRA_NEEDS_YOU_NOTIFICATION_ID to identity.notificationId,
            ),
        )
    }
}

/** Content tap: same deep-link extras as the Open run action, distinct request code. */
internal fun needsYouContentPendingIntent(
    context: Context,
    identity: NeedsYouNotificationIdentity,
    instanceId: String,
    runId: String,
): PendingIntent = PendingIntent.getActivity(
    context,
    needsYouActionRequestCodes(identity).content,
    needsYouActionSpec(NeedsYouQuickAction.OPEN_RUN, identity, instanceId, runId)
        .toOpenRunIntent(context),
    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
)

internal fun needsYouOpenRunPendingIntent(
    context: Context,
    spec: NeedsYouActionSpec,
): PendingIntent = PendingIntent.getActivity(
    context,
    spec.requestCode,
    spec.toOpenRunIntent(context),
    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
)

internal fun needsYouCopyRunIdPendingIntent(
    context: Context,
    spec: NeedsYouActionSpec,
): PendingIntent = PendingIntent.getBroadcast(
    context,
    spec.requestCode,
    Intent(context, NeedsYouNotificationActionReceiver::class.java).applySpec(spec),
    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
)

private fun NeedsYouActionSpec.toOpenRunIntent(context: Context): Intent =
    Intent(context, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        .applySpec(this)

private fun Intent.applySpec(spec: NeedsYouActionSpec): Intent = apply {
    action = spec.action
    spec.extras.forEach { (key, value) ->
        when (value) {
            is String -> putExtra(key, value)
            is Int -> putExtra(key, value)
        }
    }
}
