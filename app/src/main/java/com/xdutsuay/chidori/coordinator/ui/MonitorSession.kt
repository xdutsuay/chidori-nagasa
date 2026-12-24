package com.xdutsuay.chidori.coordinator.ui

import com.xdutsuay.chidori.coordinator.ReconnectBackoff
import com.xdutsuay.chidori.coordinator.model.AgentRunDetail
import com.xdutsuay.chidori.coordinator.model.AgentRunSummary
import com.xdutsuay.chidori.coordinator.model.CoordinatorStatus
import com.xdutsuay.chidori.coordinator.model.PairedInstance
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** At most this many desktops are monitored at once (plan §2.5). */
internal const val MAX_MONITOR_SESSIONS = 3

/** Cadence for the session whose chip is selected (plan §4.2). */
internal const val MONITOR_VISIBLE_INTERVAL_MILLIS = 3_000L

/** Cadence for the other open sessions while the monitor surface is open (plan §4.2). */
internal const val MONITOR_HIDDEN_INTERVAL_MILLIS = 15_000L

/** One chip in the monitor's session row. */
data class MonitorSessionTab(
    val instanceId: String,
    val displayName: String,
    val isVisible: Boolean,
)

/**
 * Everything one desktop's monitor owns (MULTI-DESKTOP-COMPANION-PLAN §2.5/§3.2,
 * slice M6): status, runs, open detail, running steps, needs-you cursor, the
 * failure counter and its own reconnect budget.
 *
 * Extracted out of `ChidoriViewModel`'s single monitored-instance fields so
 * that a failure on one desktop can only ever touch that desktop's session:
 * no shared counter, no shared backoff, no shared cursor.
 *
 * Main-dispatcher only, like the ViewModel that drives it.
 */
internal class MonitorSession(instance: PairedInstance) {
    val instanceId: String = instance.instanceId.value

    var instance: PairedInstance = instance
        private set

    val status = MutableStateFlow<CoordinatorStatus?>(null)
    val statusMessage = MutableStateFlow<String?>(null)
    val runs = MutableStateFlow<List<AgentRunSummary>>(emptyList())
    val runDetail = MutableStateFlow<AgentRunDetail?>(null)
    val runningSteps = MutableStateFlow<Map<String, String>>(emptyMap())
    val lastUpdated = MutableStateFlow<Long?>(null)
    val stale = MutableStateFlow(false)
    val authLost = MutableStateFlow(false)

    /** The run whose detail dialog is open (this session only). */
    var detailRunId: String? = null

    /** Failures in a row for this desktop; never shared with another session. */
    var consecutiveFailures: Int = 0
        private set

    /** needs_you long-poll cursor, per session (plan §4.2 rule 9). */
    var notifySince: Long = 0L

    /** One durable lastConnected write per successful connection episode. */
    var connectedRecorded: Boolean = false

    /** This desktop's own reconnect budget. */
    val backoff = ReconnectBackoff()

    /** Wakes this session's loops early ("Retry now", visibility change). */
    val wake = Channel<Unit>(Channel.CONFLATED)

    var monitorJob: Job? = null
    var notifyJob: Job? = null

    fun updateInstance(updated: PairedInstance): Boolean {
        if (updated == instance) return false
        instance = updated
        return true
    }

    fun recordFailure(): Int {
        consecutiveFailures += 1
        return consecutiveFailures
    }

    fun recordSuccess() {
        consecutiveFailures = 0
    }

    fun resetFailures() {
        consecutiveFailures = 0
        backoff.reset()
    }

    fun requestWake() {
        wake.trySend(Unit)
    }

    fun drainWake() {
        while (wake.tryReceive().isSuccess) {
            // drop wake-ups that belong to a previous loop iteration
        }
    }

    /** Cancels this session's jobs (never another session's). */
    fun stopJobs() {
        monitorJob?.cancel()
        monitorJob = null
        notifyJob?.cancel()
        notifyJob = null
        drainWake()
    }
}

/**
 * Process-wide holder of the open monitor sessions (M6). Lives on `App`, so a
 * configuration change (or a second Chidori ViewModel on a tablet) reuses the
 * same sessions instead of losing their status, runs and needs-you cursor.
 *
 * Surface leases decide what may poll: a session with no lease keeps its data
 * but its jobs are stopped. Several surfaces can hold the same session at
 * once; only the last release makes it idle. Pure bookkeeping so the cap,
 * visibility and lease rules are unit-testable without a ViewModel.
 */
internal class CompanionSessions(
    private val maxSessions: Int = MAX_MONITOR_SESSIONS,
) {
    private val _sessions = MutableStateFlow<List<MonitorSession>>(emptyList())
    val sessions: StateFlow<List<MonitorSession>> = _sessions.asStateFlow()

    private val _visibleSessionId = MutableStateFlow<String?>(null)
    val visibleSessionId: StateFlow<String?> = _visibleSessionId.asStateFlow()

    /** Process-wide link chips (plan §3.3): survive rotation/recreation with the sessions. */
    private val _linkStates = MutableStateFlow<Map<String, CompanionLinkInfo>>(emptyMap())
    val linkStates: StateFlow<Map<String, CompanionLinkInfo>> = _linkStates.asStateFlow()

    /** instance id -> number of surfaces currently holding it. */
    private val _leases = MutableStateFlow<Map<String, Int>>(emptyMap())
    val leaseCounts: StateFlow<Map<String, Int>> = _leases.asStateFlow()

    fun updateLink(instanceId: String, transform: (CompanionLinkInfo?) -> CompanionLinkInfo) {
        _linkStates.value = _linkStates.value + (instanceId to transform(_linkStates.value[instanceId]))
    }

    fun setLink(instanceId: String, info: CompanionLinkInfo) {
        _linkStates.value = _linkStates.value + (instanceId to info)
    }

    fun removeLink(instanceId: String) {
        if (_linkStates.value.containsKey(instanceId)) {
            _linkStates.value = _linkStates.value - instanceId
        }
    }

    fun pruneLinks(known: Set<String>) {
        _linkStates.update { it.filterKeys(known::contains) }
    }

    fun sessionFor(instanceId: String): MonitorSession? =
        _sessions.value.firstOrNull { it.instanceId == instanceId }

    fun visibleSession(): MonitorSession? = _visibleSessionId.value?.let(::sessionFor)

    fun hasCapacity(): Boolean = _sessions.value.size < maxSessions

    /**
     * Opens [instance]'s session (or reuses the existing one) and makes it
     * the visible chip. Returns null at the cap; callers must not silently
     * evict a session the user still has open.
     */
    fun open(instance: PairedInstance): MonitorSession? {
        val existing = sessionFor(instance.instanceId.value)
        if (existing != null) {
            existing.updateInstance(instance)
            select(existing.instanceId)
            return existing
        }
        if (!hasCapacity()) return null
        val session = MonitorSession(instance)
        _sessions.value = _sessions.value + session
        _visibleSessionId.value = session.instanceId
        return session
    }

    /** Switches the visible chip; true when the selection changed. */
    fun select(instanceId: String): Boolean {
        if (sessionFor(instanceId) == null) return false
        if (_visibleSessionId.value == instanceId) return false
        _visibleSessionId.value = instanceId
        return true
    }

    /** Claims one surface lease. False when the session isn't open. */
    fun acquire(instanceId: String): Boolean {
        if (sessionFor(instanceId) == null) return false
        _leases.update { it + (instanceId to ((it[instanceId] ?: 0) + 1)) }
        return true
    }

    /** Drops one surface lease; true when that was the last one. */
    fun release(instanceId: String): Boolean {
        val count = _leases.value[instanceId] ?: return false
        if (count <= 1) {
            _leases.update { it - instanceId }
            return true
        }
        _leases.update { it + (instanceId to (count - 1)) }
        return false
    }

    fun isHeld(instanceId: String): Boolean = (_leases.value[instanceId] ?: 0) > 0

    /**
     * Closes one desktop's session (scoped: no other session is touched) and
     * moves the visible chip to the remaining one, if any.
     */
    fun close(instanceId: String): MonitorSession? {
        val session = sessionFor(instanceId) ?: return null
        session.stopJobs()
        _leases.update { it - instanceId }
        val remaining = _sessions.value.filterNot { it.instanceId == instanceId }
        _sessions.value = remaining
        if (_visibleSessionId.value == instanceId) {
            _visibleSessionId.value = remaining.lastOrNull()?.instanceId
        }
        return session
    }

    fun pollIntervalMillis(instanceId: String): Long =
        if (_visibleSessionId.value == instanceId) {
            MONITOR_VISIBLE_INTERVAL_MILLIS
        } else {
            MONITOR_HIDDEN_INTERVAL_MILLIS
        }

    fun tabs(): List<MonitorSessionTab> {
        val visible = _visibleSessionId.value
        return _sessions.value.map {
            MonitorSessionTab(
                instanceId = it.instanceId,
                displayName = it.instance.displayName,
                isVisible = it.instanceId == visible,
            )
        }
    }

    /**
     * Reconciles with Room: refreshes records and drops sessions for desktops
     * that are no longer paired (their leases and jobs go with them).
     */
    fun sync(paired: List<PairedInstance>) {
        val byId = paired.associateBy { it.instanceId.value }
        var changed = false
        val kept = _sessions.value.mapNotNull { session ->
            val updated = byId[session.instanceId]
            if (updated == null) {
                session.stopJobs()
                changed = true
                null
            } else {
                if (session.updateInstance(updated)) changed = true
                session
            }
        }
        _leases.update { it.filterKeys(byId::containsKey) }
        pruneLinks(byId.keys)
        if (!changed) return
        _sessions.value = kept
        if (_visibleSessionId.value != null &&
            kept.none { it.instanceId == _visibleSessionId.value }
        ) {
            _visibleSessionId.value = kept.lastOrNull()?.instanceId
        }
    }

    fun clear() {
        _sessions.value.forEach { it.stopJobs() }
        _sessions.value = emptyList()
        _visibleSessionId.value = null
        _leases.value = emptyMap()
        _linkStates.value = emptyMap()
    }
}
