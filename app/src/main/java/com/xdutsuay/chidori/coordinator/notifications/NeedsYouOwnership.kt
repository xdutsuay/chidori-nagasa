package com.xdutsuay.chidori.coordinator.notifications

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Who is responsible for one desktop's needs-you polling (plan §4.2 rule 9, §5.3). */
internal enum class NeedsYouOwner {
    /** An actively held monitor session owns the authoritative `/notifications` cursor. */
    MONITOR,

    /** [NeedsYouBadgePoller] covers desktops without an active monitor session. */
    BADGE,
}

/**
 * Process-wide ownership and `/notifications` cursor per desktop.
 *
 * Exactly one owner polls a desktop's needs-you state at a time. The inbox is
 * a reader only and defers to whichever owner holds the desktop. Keeping the
 * cursor here (rather than inside a monitor session that gets closed) means an
 * ownership hand-off neither replays old events nor loses events that arrived
 * while the other owner was active.
 */
internal class NeedsYouOwnership {
    private val _owners = MutableStateFlow<Map<String, NeedsYouOwner>>(emptyMap())
    val owners: StateFlow<Map<String, NeedsYouOwner>> = _owners.asStateFlow()

    private val _cursors = MutableStateFlow<Map<String, Long>>(emptyMap())
    val cursors: StateFlow<Map<String, Long>> = _cursors.asStateFlow()

    fun ownerFor(instanceId: String): NeedsYouOwner? = _owners.value[instanceId]

    fun isOwnedBy(instanceId: String, owner: NeedsYouOwner): Boolean = ownerFor(instanceId) == owner

    fun isMonitorOwned(instanceId: String): Boolean = isOwnedBy(instanceId, NeedsYouOwner.MONITOR)

    fun cursorFor(instanceId: String): Long = _cursors.value[instanceId] ?: 0L

    /** True once a monitor or badge catch-up has established this desktop's cursor. */
    fun hasCursor(instanceId: String): Boolean = _cursors.value.containsKey(instanceId)

    /** Monotonic: a late or stale response can never rewind the event cursor. */
    @Synchronized
    fun advanceCursor(instanceId: String, cursor: Long): Boolean {
        if (cursor <= cursorFor(instanceId)) return false
        _cursors.update { it + (instanceId to cursor) }
        return true
    }

    /**
     * Claims [instanceId] for [owner] (a monitor session always wins over the
     * badge poller). Returns the previous owner, null when it was unowned.
     */
    @Synchronized
    fun claim(instanceId: String, owner: NeedsYouOwner): NeedsYouOwner? {
        val previous = _owners.value[instanceId]
        if (previous == owner) return previous
        _owners.update { it + (instanceId to owner) }
        return previous
    }

    /** Claims [instanceId] only when unowned; false when another owner won the race. */
    @Synchronized
    fun claimIfUnowned(instanceId: String, owner: NeedsYouOwner): Boolean {
        if (_owners.value.containsKey(instanceId)) return false
        _owners.update { it + (instanceId to owner) }
        return true
    }

    /** Releases [instanceId] only if [owner] currently holds it. */
    @Synchronized
    fun release(instanceId: String, owner: NeedsYouOwner): Boolean {
        if (_owners.value[instanceId] != owner) return false
        _owners.update { it - instanceId }
        return true
    }

    /** Drops owners and cursors for desktops that are no longer paired. */
    @Synchronized
    fun retainOnly(instanceIds: Set<String>) {
        _owners.update { it.filterKeys(instanceIds::contains) }
        _cursors.update { it.filterKeys(instanceIds::contains) }
    }

    @Synchronized
    fun clear() {
        _owners.value = emptyMap()
        _cursors.value = emptyMap()
    }
}
