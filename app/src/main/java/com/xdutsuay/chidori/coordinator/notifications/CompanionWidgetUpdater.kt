package com.xdutsuay.chidori.coordinator.notifications

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper

/**
 * Process-wide, throttled bridge from [NeedsYouBadgeStore] changes to home-screen
 * widget paints. Call [refresh] from the badge poller, monitor driver and unpair
 * paths; no polling cadence is changed.
 *
 * Safe to call from any thread (painting happens on the main thread) and from
 * JVM unit tests: no Android API is touched until [ensureInstalled] / [install]
 * has been called from `App.onCreate`.
 */
@Suppress("StaticFieldLeak") // installedContext holds applicationContext only, never an Activity.
object CompanionWidgetUpdater {

    private val lock = Any()
    private val tracker = CompanionWidgetStateTracker()
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    @Volatile
    var desktopNames: Map<String, String> = emptyMap()
        private set

    @Volatile
    private var installedContext: Context? = null
    private var paintPosted = false
    private var trailingRunnable: Runnable? = null

    /** Called from App.onCreate; paints the initial state once. */
    fun install(context: Context) {
        val appContext = context.applicationContext
        ensureInstalled(appContext)
        refresh(appContext)
    }

    /** Sets [installedContext] without triggering a paint (used by onUpdate). */
    fun ensureInstalled(context: Context) {
        if (installedContext == null) installedContext = context.applicationContext
    }

    /** Optional friendly names for instance keys, from the paired-instances list. */
    fun setDesktopNames(names: Map<String, String>) {
        if (desktopNames == names) return
        desktopNames = names
        refresh(installedContext)
    }

    /**
     * Requests a throttled widget refresh. [context] may be null in code paths
     * exercised by pure JVM tests; in that case only an installed app context
     * can satisfy the request.
     */
    fun refresh(context: Context?) {
        val ctx = context?.applicationContext ?: installedContext ?: return
        ensureInstalled(ctx)
        synchronized(lock) {
            if (paintPosted) return
            paintPosted = true
        }
        mainHandler.post {
            synchronized(lock) { paintPosted = false }
            paint(ctx)
        }
    }

    /** Called when the last widget instance is removed. */
    fun onWidgetsRemoved() {
        synchronized(lock) {
            cancelTrailingLocked()
            tracker.reset()
        }
    }

    private fun paint(ctx: Context) {
        val manager = AppWidgetManager.getInstance(ctx)
        val ids = widgetIds(ctx, manager)
        if (ids.isEmpty()) return
        val state = companionWidgetState(NeedsYouBadgeStore.counts.value, desktopNames)
        val allowed = synchronized(lock) {
            val now = System.currentTimeMillis()
            val ok = tracker.onState(state, now)
            if (ok) {
                cancelTrailingLocked()
            }
            ok
        }
        if (allowed) {
            CompanionWidgetProvider.updateWidgets(ctx, manager, ids, state)
        } else {
            scheduleTrailing(ctx)
        }
    }

    private fun scheduleTrailing(ctx: Context) {
        synchronized(lock) {
            if (trailingRunnable != null) return
            val now = System.currentTimeMillis()
            // Small slack so the throttle window is definitely elapsed on fire.
            val delay = (tracker.nextFlushDelayMs(now) ?: CompanionWidgetUpdateThrottle.DEFAULT_MIN_INTERVAL_MS) + 50L
            val runnable = Runnable {
                synchronized(lock) { trailingRunnable = null }
                val state = synchronized(lock) { tracker.consumePending(System.currentTimeMillis()) }
                    ?: return@Runnable
                val manager = AppWidgetManager.getInstance(ctx)
                val ids = widgetIds(ctx, manager)
                if (ids.isNotEmpty()) CompanionWidgetProvider.updateWidgets(ctx, manager, ids, state)
            }
            trailingRunnable = runnable
            mainHandler.postDelayed(runnable, delay)
        }
    }

    private fun cancelTrailingLocked() {
        trailingRunnable?.let { mainHandler.removeCallbacks(it) }
        trailingRunnable = null
    }

    private fun widgetIds(ctx: Context, manager: AppWidgetManager): IntArray =
        manager.getAppWidgetIds(ComponentName(ctx, CompanionWidgetProvider::class.java))
}
