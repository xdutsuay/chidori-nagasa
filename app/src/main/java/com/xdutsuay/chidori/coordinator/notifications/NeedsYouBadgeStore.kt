package com.xdutsuay.chidori.coordinator.notifications

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** One desktop's needs-you count; [stale] means the last poll failed and the count is last known. */
data class NeedsYouDesktopCount(
    val count: Int = 0,
    val stale: Boolean = false,
)

/**
 * Process-wide needs-you counts per desktop for the hub drawer badge
 * (MULTI-DESKTOP-COMPANION-PLAN §5.3, slice M5).
 *
 * Replaces the old last-writer-wins single integer: each paired desktop has
 * its own entry, [total] is the aggregate Android shows, and an unreachable
 * desktop keeps its last known count marked [NeedsYouDesktopCount.stale]
 * instead of silently dropping to zero.
 */
object NeedsYouBadgeStore {
    private val _counts = MutableStateFlow<Map<String, NeedsYouDesktopCount>>(emptyMap())
    val counts: StateFlow<Map<String, NeedsYouDesktopCount>> = _counts.asStateFlow()

    private val _total = MutableStateFlow(0)

    /** Aggregate across desktops (the app badge / home banner number). */
    val total: StateFlow<Int> = _total.asStateFlow()

    /** Backwards-compatible name for the aggregate used by the home drawer. */
    val count: StateFlow<Int> get() = total

    fun countFor(instanceId: String): Int = _counts.value[instanceId]?.count ?: 0

    fun setCount(instanceId: String, count: Int, stale: Boolean = false) {
        _counts.update {
            it + (instanceId to NeedsYouDesktopCount(count.coerceAtLeast(0), stale))
        }
        recomputeTotal()
    }

    /** Keeps the last known count but marks it as not current (desktop unreachable). */
    fun markStale(instanceId: String) {
        _counts.update { counts ->
            val current = counts[instanceId] ?: return@update counts
            if (current.stale) return@update counts
            counts + (instanceId to current.copy(stale = true))
        }
    }

    fun bump(instanceId: String, by: Int = 1) {
        if (by <= 0) return
        _counts.update { counts ->
            val current = counts[instanceId] ?: NeedsYouDesktopCount()
            counts + (instanceId to current.copy(count = current.count + by, stale = false))
        }
        recomputeTotal()
    }

    /** Drops entries for desktops that are no longer paired. */
    fun retainOnly(instanceIds: Set<String>) {
        val before = _counts.value.size
        _counts.update { counts -> counts.filterKeys { it in instanceIds } }
        if (_counts.value.size != before) recomputeTotal()
    }

    /** Drops one unpaired desktop's entry immediately (its notifications are gone too). */
    fun remove(instanceId: String) {
        if (_counts.value[instanceId] == null) return
        _counts.update { it - instanceId }
        recomputeTotal()
    }

    fun clear() {
        _counts.value = emptyMap()
        _total.value = 0
    }

    private fun recomputeTotal() {
        _total.value = _counts.value.values.sumOf { it.count }
    }
}
