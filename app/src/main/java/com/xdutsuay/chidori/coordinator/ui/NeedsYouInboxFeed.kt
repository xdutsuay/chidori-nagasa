package com.xdutsuay.chidori.coordinator.ui

import com.xdutsuay.chidori.coordinator.CoordinatorMonitorSource
import com.xdutsuay.chidori.coordinator.model.AgentRunState
import com.xdutsuay.chidori.coordinator.model.PairedInstance
import com.xdutsuay.chidori.coordinator.notifications.DesktopPollBackoff
import com.xdutsuay.chidori.coordinator.notifications.NeedsYouOwnership
import com.xdutsuay.chidori.coordinator.notifications.NeedsYouOwner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Read-only needs-you inbox feed (M5 hardening): polls `/runs` with per-desktop
 * backoff only for desktops not owned by an active monitor session, and reads
 * the monitor session's authoritative runs for owned desktops instead of
 * double-polling them. Never writes the badge store.
 *
 * Pure JVM class so ownership deferral and hand-off are unit-testable.
 */
internal class NeedsYouInboxFeed(
    private val coordinator: CoordinatorMonitorSource,
    private val ownership: NeedsYouOwnership,
    private val sessions: CompanionSessions,
    private val pollMs: Long = POLL_MS,
) {
    private val _items = MutableStateFlow<List<NeedsYouInboxItem>>(emptyList())
    val items: StateFlow<List<NeedsYouInboxItem>> = _items.asStateFlow()

    private val _staleInstanceIds = MutableStateFlow<Set<String>>(emptySet())
    val staleInstanceIds: StateFlow<Set<String>> = _staleInstanceIds.asStateFlow()

    val statusMessage = MutableStateFlow<String?>(null)

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    private val mutex = Mutex()
    private var paired: List<PairedInstance> = emptyList()
    private var foreground = true

    /** Last known rows per desktop, kept while a desktop is unreachable. */
    private val cached = mutableMapOf<String, List<NeedsYouInboxItem>>()
    private val nextPollAt = mutableMapOf<String, Long>()
    private val unreachable = mutableSetOf<String>()
    private val backoff = DesktopPollBackoff(pollMs)
    private var monitorOwned = emptySet<String>()

    fun onPairedChanged(list: List<PairedInstance>) {
        paired = list
        val ids = list.mapTo(mutableSetOf()) { it.instanceId.value }
        backoff.retainOnly(ids)
        nextPollAt.keys.retainAll(ids)
        cached.keys.retainAll(ids)
        unreachable.retainAll(ids)
    }

    /** Foreground-only polling; returning resets every desktop's backoff. */
    suspend fun onForeground() {
        foreground = true
        nextPollAt.clear()
        refresh()
    }

    suspend fun onBackground() {
        foreground = false
    }

    /** Called on ownership changes so a newly released desktop is polled promptly. */
    suspend fun onOwnershipChanged() {
        val owned = ownership.owners.value
            .filterValues { it == NeedsYouOwner.MONITOR }
            .keys
        (monitorOwned - owned).forEach { nextPollAt.remove(it) }
        monitorOwned = owned
        if (foreground) refresh()
    }

    suspend fun refresh() {
        if (!foreground) return
        mutex.withLock { refreshOnce() }
    }

    private suspend fun refreshOnce() {
        if (paired.isEmpty()) {
            _items.value = emptyList()
            _staleInstanceIds.value = emptySet()
            statusMessage.value = null
            return
        }
        _loading.value = true
        val now = System.currentTimeMillis()
        var lastError: String? = null
        for (instance in paired) {
            val id = instance.instanceId.value
            if (ownership.isMonitorOwned(id)) {
                // Defer to the monitor session's authoritative runs/cursor.
                nextPollAt.remove(id)
                unreachable -= id
                val session = sessions.sessionFor(id)
                if (session != null) {
                    if (session.stale.value) {
                        unreachable += id
                    } else {
                        cached[id] = session.runs.value
                            .filter { it.state == AgentRunState.NEEDS_YOU }
                            .map { run -> NeedsYouInboxItem(id, instance.displayName, run) }
                    }
                }
                continue
            }
            if (now < (nextPollAt[id] ?: 0L)) continue
            runCatching {
                coordinator.listRuns(instance.instanceId)
            }.onSuccess { runs ->
                cached[id] = runs
                    .filter { it.state == AgentRunState.NEEDS_YOU }
                    .map { run -> NeedsYouInboxItem(id, instance.displayName, run) }
                unreachable -= id
                nextPollAt[id] = now + backoff.onSuccess(id)
            }.onFailure { e ->
                lastError = e.message
                unreachable += id
                nextPollAt[id] = now + backoff.onFailure(id)
            }
        }
        _items.value = paired.flatMap { cached[it.instanceId.value].orEmpty() }
        _staleInstanceIds.value = unreachable.toSet()
        statusMessage.value = if (_items.value.isEmpty() && lastError != null) lastError else null
        _loading.value = false
    }

    internal companion object {
        const val POLL_MS = 15_000L
    }
}
