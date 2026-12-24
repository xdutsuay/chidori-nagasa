package com.xdutsuay.chidori.coordinator.notifications

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import com.xdutsuay.chidori.MainActivity
import com.xdutsuay.chidori.R

/**
 * Phone home-screen widget showing the aggregate needs-you count and the top
 * desktop, with one tap to the Needs-you inbox (COMPANION-FEATURE-GAPS.md §4
 * P2-2). Plain [AppWidgetProvider] + [RemoteViews] so no Glance dependency is
 * added; the root is the tap target (widget minHeight 48dp) and uses the
 * existing app icon.
 *
 * The tap reuses [ACTION_OPEN_NEEDS_YOU]. Passing no run id (and optionally
 * [EXTRA_NEEDS_YOU_INSTANCE_ID] for the top desktop) distinguishes the inbox
 * from a notification tap's single-run monitor deep link, which carries both
 * instance and run ids.
 */
class CompanionWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        CompanionWidgetUpdater.ensureInstalled(context)
        if (appWidgetIds.isEmpty()) return
        val state = companionWidgetState(NeedsYouBadgeStore.counts.value, CompanionWidgetUpdater.desktopNames)
        updateWidgets(context, appWidgetManager, appWidgetIds, state)
    }

    override fun onDisabled(context: Context) {
        CompanionWidgetUpdater.onWidgetsRemoved()
        super.onDisabled(context)
    }

    companion object {
        private const val REQUEST_CODE_OPEN_NEEDS_YOU = 0x4357_4944

        fun updateWidgets(
            context: Context,
            manager: AppWidgetManager,
            appWidgetIds: IntArray,
            state: CompanionWidgetState,
        ) {
            val views = buildViews(context, state)
            appWidgetIds.forEach { id -> manager.updateAppWidget(id, views) }
        }

        internal fun buildViews(context: Context, state: CompanionWidgetState): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.companion_widget)
            views.setOnClickPendingIntent(
                R.id.companion_widget_root,
                openInboxPendingIntent(context, state.topDesktopId),
            )

            if (state.isEmpty) {
                // No misleading badge number when nothing needs you.
                views.setViewVisibility(R.id.companion_widget_count, View.INVISIBLE)
                val emptyText = buildString {
                    append(context.getString(R.string.companion_widget_empty))
                    if (state.isStale) {
                        append(" · ").append(context.getString(R.string.companion_widget_stale))
                    }
                }
                views.setTextViewText(R.id.companion_widget_detail, emptyText)
            } else {
                views.setViewVisibility(R.id.companion_widget_count, View.VISIBLE)
                views.setTextViewText(R.id.companion_widget_count, state.badgeCount.toString())
                val detail = listOfNotNull(
                    state.topDesktopName?.let {
                        context.getString(R.string.companion_widget_top_desktop, it)
                    },
                    if (state.isStale) context.getString(R.string.companion_widget_stale) else null,
                ).joinToString(" · ")
                views.setTextViewText(R.id.companion_widget_detail, detail)
            }
            return views
        }

        private fun openInboxPendingIntent(
            context: Context,
            topDesktopId: String?,
        ): PendingIntent {
            val intent = Intent(context, MainActivity::class.java).apply {
                action = ACTION_OPEN_NEEDS_YOU
                // No EXTRA_NEEDS_YOU_RUN_ID => MainActivity opens the Needs-you
                // inbox instead of a single monitor run.
                if (topDesktopId != null) putExtra(EXTRA_NEEDS_YOU_INSTANCE_ID, topDesktopId)
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            // Android 12+ requires an explicit mutability flag; immutable is
            // sufficient because nothing fills this PendingIntent in later.
            return PendingIntent.getActivity(
                context,
                REQUEST_CODE_OPEN_NEEDS_YOU,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }
    }
}
