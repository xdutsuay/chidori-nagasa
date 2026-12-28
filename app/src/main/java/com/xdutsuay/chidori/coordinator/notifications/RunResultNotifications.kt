package com.xdutsuay.chidori.coordinator.notifications

import android.content.Context
import com.xdutsuay.chidori.coordinator.model.CompanionNotificationEvent

/**
 * Opt-in desktop run-result notifications (P2-2, phone-only).
 *
 * `GET /notifications` already delivers `running` | `completed` | `failed` |
 * `needs_you` events. The needs_you path posts an urgent alert unconditionally;
 * completed/failed alerts are opt-in because a busy desktop would otherwise
 * spam the phone for every ordinary run. Off by default.
 */
internal object RunResultNotifications {
    const val PREFS_NAME = "companion_prefs"
    const val KEY_ENABLED = "notify_run_results"

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ENABLED, enabled).apply()
    }
}

internal enum class RunResultKind {
    COMPLETED,
    FAILED,
}

internal data class RunResultEvent(
    val runId: String,
    val reason: String,
    val kind: RunResultKind,
)

/** Exact wire tokens — no prefix/contains matching (same discipline as needs_you). */
internal const val COMPLETED_WIRE_TOKEN = "completed"
internal const val FAILED_WIRE_TOKEN = "failed"

/** Dispatches completed/failed events in page order; returns the dispatched count. */
internal fun dispatchRunResults(
    events: List<CompanionNotificationEvent>,
    notifier: (RunResultEvent) -> Unit,
): Int {
    var dispatched = 0
    for (event in events) {
        val kind = when (event.state) {
            COMPLETED_WIRE_TOKEN -> RunResultKind.COMPLETED
            FAILED_WIRE_TOKEN -> RunResultKind.FAILED
            else -> continue
        }
        notifier(RunResultEvent(event.runId, event.reason, kind))
        dispatched++
    }
    return dispatched
}
