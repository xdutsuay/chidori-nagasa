package com.xdutsuay.chidori.coordinator.notifications

/**
 * Honest presentation status for the phone home-screen needs-you widget.
 *
 * A widget showing a number with no context is misleading when nothing needs
 * you, and a widget showing a live count is misleading when the last poll
 * failed. [EMPTY] means no needs-you runs across all desktops; [STALE] means
 * a desktop was unreachable and its count is last known (possibly zero).
 */
enum class CompanionWidgetStatus {
    EMPTY,
    ACTIVE,
    STALE,
}

/**
 * Pure projection of [NeedsYouBadgeStore]'s per-desktop counts for the widget.
 * No Android imports so the aggregation and empty/error rules are JVM-testable.
 */
data class CompanionWidgetState(
    val totalCount: Int = 0,
    /** Instance keys (or friendly names when supplied) of desktops with count > 0. */
    val desktopNames: List<String> = emptyList(),
    val topDesktopName: String? = null,
    /** Instance key of [topDesktopName], used by the widget's inbox deep link. */
    val topDesktopId: String? = null,
    val topDesktopCount: Int = 0,
    val staleDesktopCount: Int = 0,
    val status: CompanionWidgetStatus = CompanionWidgetStatus.EMPTY,
) {
    val isEmpty: Boolean get() = status == CompanionWidgetStatus.EMPTY
    val isStale: Boolean get() = status == CompanionWidgetStatus.STALE

    /** True when a desktop's last poll failed (last known count, not live). */
    val isError: Boolean get() = isStale

    /** Zero for [CompanionWidgetStatus.EMPTY]: never show a misleading badge. */
    val badgeCount: Int get() = if (isEmpty) 0 else totalCount.coerceAtLeast(0)

    /**
     * Meaningful transitions must not wait out the update throttle (e.g. the
     * widget going empty must drop its badge immediately, not after 5 s).
     */
    fun requiresImmediateRefresh(previous: CompanionWidgetState?): Boolean {
        if (previous == null) return true
        return (previous.isEmpty != isEmpty) ||
            (previous.isStale != isStale) ||
            (previous.staleDesktopCount != staleDesktopCount) ||
            (previous.topDesktopId != topDesktopId) ||
            (previous.topDesktopName != topDesktopName)
    }
}

/**
 * Derive widget display data from [NeedsYouBadgeStore.counts] (a per-desktop
 * map of instance key -> [NeedsYouDesktopCount]).
 *
 * [displayNames] optionally maps instance keys to friendly desktop names; keys
 * are used as-is when no friendly name is known. Blank keys are ignored.
 */
fun companionWidgetState(
    counts: Map<String, NeedsYouDesktopCount>,
    displayNames: Map<String, String> = emptyMap(),
): CompanionWidgetState {
    val entries = counts.mapNotNull { (id, entry) ->
        val name = displayNames[id]?.takeUnless { it.isBlank() }
            ?: id.takeUnless { it.isBlank() }
            ?: return@mapNotNull null
        Triple(id, name, NeedsYouDesktopCount(entry.count.coerceAtLeast(0), entry.stale))
    }
    val totalCount = entries.sumOf { it.third.count }
    val staleDesktopCount = entries.count { it.third.stale }
    // Deterministic order: highest count first, then display name so ties are stable.
    val needingYou = entries
        .filter { it.third.count > 0 }
        .sortedWith(
            compareByDescending<Triple<String, String, NeedsYouDesktopCount>> { it.third.count }
                .thenBy { it.second },
        )
    val status = when {
        totalCount > 0 && staleDesktopCount > 0 -> CompanionWidgetStatus.STALE
        totalCount > 0 -> CompanionWidgetStatus.ACTIVE
        staleDesktopCount > 0 -> CompanionWidgetStatus.STALE
        else -> CompanionWidgetStatus.EMPTY
    }
    val top = needingYou.firstOrNull()
    return CompanionWidgetState(
        totalCount = totalCount,
        desktopNames = needingYou.map { it.second },
        topDesktopName = top?.second,
        // Keep the instance key (not necessarily the friendly name) for the link.
        topDesktopId = top?.first,
        topDesktopCount = top?.third?.count ?: 0,
        staleDesktopCount = staleDesktopCount,
        status = status,
    )
}

/**
 * Throttles widget paints so frequent tiny badge fluctuations do not spam
 * AppWidgetManager. Leading-edge immediate, with a trailing refresh for the
 * last suppressed state. [force] bypasses the window for important transitions.
 */
class CompanionWidgetUpdateThrottle(
    val minIntervalMs: Long = DEFAULT_MIN_INTERVAL_MS,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    private var lastAllowedAtMs: Long? = null
    private var pendingSinceMs: Long? = null

    fun shouldUpdate(nowMs: Long = nowMillis(), force: Boolean = false): Boolean {
        if (force || isWindowElapsed(nowMs)) {
            markUpdated(nowMs)
            return true
        }
        if (pendingSinceMs == null) pendingSinceMs = nowMs
        return false
    }

    fun isWindowElapsed(nowMs: Long = nowMillis()): Boolean {
        val last = lastAllowedAtMs ?: return true
        if (nowMs < last) return true // device clock moved backwards
        return nowMs - last >= minIntervalMs
    }

    fun nextUpdateAtMs(): Long? =
        lastAllowedAtMs?.let { it + minIntervalMs }

    /** True when a suppressed update is waiting, whether or not it is due yet. */
    fun hasPendingState(): Boolean = pendingSinceMs != null

    fun hasPending(nowMs: Long = nowMillis()): Boolean =
        hasPendingState() && isWindowElapsed(nowMs)

    /** Consumes a suppressed trailing update once the interval has elapsed. */
    fun consumePending(nowMs: Long = nowMillis()): Boolean {
        if (!hasPending(nowMs)) return false
        markUpdated(nowMs)
        return true
    }

    fun reset() {
        lastAllowedAtMs = null
        pendingSinceMs = null
    }

    private fun markUpdated(nowMs: Long) {
        lastAllowedAtMs = nowMs
        pendingSinceMs = null
    }

    companion object {
        const val DEFAULT_MIN_INTERVAL_MS = 5_000L
    }
}

/**
 * Pairs the pure state projection with the widget update throttle. Owned by
 * [CompanionWidgetUpdater]; separate from Android so both halves are testable.
 */
class CompanionWidgetStateTracker(
    private val throttle: CompanionWidgetUpdateThrottle = CompanionWidgetUpdateThrottle(),
) {
    private var latestState: CompanionWidgetState? = null
    private var shownState: CompanionWidgetState? = null

    /** Records [state] and returns true when the widget should be painted now. */
    fun onState(state: CompanionWidgetState, nowMs: Long): Boolean {
        latestState = state
        val important = state.requiresImmediateRefresh(shownState)
        if (!throttle.shouldUpdate(nowMs, force = important)) return false
        shownState = state
        return true
    }

    /** Returns the newest state if a suppressed trailing update is due. */
    fun consumePending(nowMs: Long): CompanionWidgetState? {
        if (!throttle.consumePending(nowMs)) return null
        val state = latestState ?: return null
        shownState = state
        return state
    }

    /** Milliseconds until a suppressed trailing update may be flushed. */
    fun nextFlushDelayMs(nowMs: Long): Long? {
        if (!throttle.hasPendingState()) return null
        val at = throttle.nextUpdateAtMs() ?: return 0L
        return (at - nowMs).coerceAtLeast(0L)
    }

    fun reset() {
        latestState = null
        shownState = null
        throttle.reset()
    }
}
