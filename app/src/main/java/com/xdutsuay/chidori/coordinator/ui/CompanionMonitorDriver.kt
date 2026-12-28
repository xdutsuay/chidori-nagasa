package com.xdutsuay.chidori.coordinator.ui

import android.content.Context
import com.xdutsuay.chidori.coordinator.CoordinatorMonitorSource
import com.xdutsuay.chidori.coordinator.model.AgentRunState
import com.xdutsuay.chidori.coordinator.model.AgentRunSummary
import com.xdutsuay.chidori.coordinator.model.CoordinatorStatus
import com.xdutsuay.chidori.coordinator.model.InstanceId
import com.xdutsuay.chidori.coordinator.notifications.CompanionWidgetUpdater
import com.xdutsuay.chidori.coordinator.notifications.NeedsYouBadgeStore
import com.xdutsuay.chidori.coordinator.notifications.NeedsYouEventConsumer
import com.xdutsuay.chidori.coordinator.notifications.NeedsYouOwnership
import com.xdutsuay.chidori.coordinator.notifications.NeedsYouOwner
import com.xdutsuay.chidori.coordinator.transport.isAuthLost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.cancellation.CancellationException

/**
 * Process-wide owner of the monitor + needs-you polling loops (plan §3.3,
 * §4.2 rules 1/9, slice M6 hardening). Lives on `App` and runs on the app
 * scope, so a configuration change or ChidoriViewModel recreation never
 * restarts polls or loses a session's cursor, runs, or reconnect backoff.
 *
 * Surface leases in [CompanionSessions] decide *which* desktops are driven;
 * [App.isAppInForeground] decides *whether* any loop runs at all. For every
 * actively held session the driver claims [NeedsYouOwner.MONITOR] in
 * [NeedsYouOwnership], so the badge poller and inbox defer to that desktop's
 * authoritative needs-you cursor instead of double-polling it.
 */
internal class CompanionMonitorDriver(
    private val coordinator: CoordinatorMonitorSource,
    private val sessions: CompanionSessions,
    private val ownership: NeedsYouOwnership,
    private val events: NeedsYouEventConsumer,
    private val scope: CoroutineScope,
    private val isAppInForeground: () -> Boolean,
    /** Optional app context for widget refreshes; null in JVM unit tests. */
    private val widgetContext: Context? = null,
) {
    private val _foreground = MutableStateFlow(isAppInForeground())
    val foreground: StateFlow<Boolean> = _foreground.asStateFlow()

    private var reconcileJob: Job? = null
    private val jobs = mutableMapOf<String, SessionJobs>()

    private data class SessionJobs(val monitor: Job, val notify: Job)

    /** Starts the process-wide loop-reconciliation collector (idempotent). */
    fun start() {
        if (reconcileJob?.isActive == true) return
        _foreground.value = isAppInForeground()
        reconcileJob = scope.launch {
            var initialized = false
            var lastForeground = false
            var lastVisible: String? = null
            combine(
                sessions.sessions,
                sessions.leaseCounts,
                sessions.visibleSessionId,
                _foreground,
            ) { openSessions, leases, visibleId, foreground ->
                ActiveState(
                    heldIds = openSessions
                        .filter { (leases[it.instanceId] ?: 0) > 0 }
                        .map { it.instanceId }
                        .toSet(),
                    visibleId = visibleId,
                    foreground = foreground,
                )
            }.collect { state ->
                val foregroundResumed = initialized && state.foreground && !lastForeground
                val visibilityChanged = initialized && state.visibleId != lastVisible
                lastForeground = state.foreground
                lastVisible = state.visibleId
                initialized = true
                reconcile(state.heldIds, state.foreground)
                if (foregroundResumed) {
                    // Foreground resync: one immediate retry per session, each
                    // with its own budget (plan §7 decision 7).
                    sessions.sessions.value.forEach { it.resetFailures() }
                }
                if (foregroundResumed || visibilityChanged) {
                    // Deliver exactly one fresh wake after loops are started,
                    // so the new 3 s / 15 s cadence takes effect immediately.
                    wakeAll()
                }
            }
        }
    }

    fun stop() {
        reconcileJob?.cancel()
        reconcileJob = null
        stopAll()
    }

    /** App became visible: resume held sessions and claim their needs-you ownership. */
    fun onForeground() {
        _foreground.value = true
    }

    /** App went to background: stop every loop and hand unmonitored desktops back. */
    fun onBackground() {
        _foreground.value = false
    }

    /** "Retry now" on the visible monitor: unpark one session's loops. */
    fun retry(instanceId: String) {
        val session = sessions.sessionFor(instanceId) ?: return
        session.resetFailures()
        session.authLost.value = false
        session.statusMessage.value = null
        session.requestWake()
        if (_foreground.value && sessions.isHeld(instanceId)) {
            ownership.claim(instanceId, NeedsYouOwner.MONITOR)
            startSession(session)
        }
    }

    /** Wakes every held loop early (visibility change / foreground resync). */
    fun wakeAll() {
        sessions.sessions.value.forEach { it.requestWake() }
    }

    /** Wakes one session's loops early (e.g. after a run-control action). */
    fun wake(instanceId: String) {
        sessions.sessionFor(instanceId)?.requestWake()
    }

    /** Marks a desktop's link/session as auth-lost from a monitor or long-poll failure. */
    suspend fun markAuthLost(instanceId: InstanceId, detail: String? = null) {
        val message = detail?.takeIf { it.isNotBlank() } ?: AUTH_LOST_DETAIL
        sessions.updateLink(instanceId.value) { previous ->
            linkAfterProbeFailure(
                previous,
                message,
                System.currentTimeMillis(),
                authLost = true,
            )
        }
        sessions.sessionFor(instanceId.value)?.let { session ->
            session.authLost.value = true
            session.stale.value = true
            session.status.value = CoordinatorStatus.DISCONNECTED
            session.statusMessage.value = message
        }
        runCatching { coordinator.markDesktopRequiresRepair(instanceId) }
    }

    private data class ActiveState(
        val heldIds: Set<String>,
        val visibleId: String?,
        val foreground: Boolean,
    )

    @Synchronized
    private fun reconcile(heldIds: Set<String>, foreground: Boolean) {
        val active = if (foreground) heldIds else emptySet()
        (jobs.keys - active).forEach(::stopSession)
        sessions.sessions.value
            .filter { it.instanceId in active }
            .forEach(::startSession)
    }

    @Synchronized
    private fun startSession(session: MonitorSession) {
        val id = session.instanceId
        val existing = jobs[id]
        if (existing != null && existing.monitor.isActive) {
            // A parked auth-lost session waits for Retry now / Re-pair;
            // don't relaunch a long-poll that can only hit the same 401.
            if (existing.notify.isActive || session.authLost.value) return
            jobs[id] = SessionJobs(existing.monitor, scope.launch { needsYouLoop(session) })
            return
        }
        // A monitor session always wins ownership over the badge poller.
        ownership.claim(id, NeedsYouOwner.MONITOR)
        session.drainWake()
        val monitorJob = scope.launch { monitorLoop(session) }
        val notifyJob = scope.launch { needsYouLoop(session) }
        jobs[id] = SessionJobs(monitorJob, notifyJob)
    }

    @Synchronized
    private fun stopSession(instanceId: String) {
        val pair = jobs.remove(instanceId) ?: return
        pair.monitor.cancel()
        pair.notify.cancel()
        ownership.release(instanceId, NeedsYouOwner.MONITOR)
    }

    @Synchronized
    private fun stopAll() {
        jobs.keys.toList().forEach(::stopSession)
    }

    private fun owns(id: String): Boolean =
        _foreground.value && sessions.isHeld(id) && ownership.isOwnedBy(id, NeedsYouOwner.MONITOR)

    private suspend fun monitorLoop(session: MonitorSession) {
        while (owns(session.instanceId)) {
            when (pollMonitorOnce(session)) {
                MonitorPollOutcome.SUCCESS -> {
                    session.backoff.reset()
                    awaitSessionDelay(
                        session,
                        sessions.pollIntervalMillis(session.instanceId),
                    )
                }
                MonitorPollOutcome.RETRYABLE_FAILURE -> {
                    awaitSessionDelay(session, session.backoff.nextDelayMillis())
                }
                MonitorPollOutcome.AUTH_LOST -> {
                    // Parked: "Retry now" and "Re-pair" both wake this.
                    session.wake.receive()
                    session.backoff.reset()
                }
            }
        }
    }

    private suspend fun awaitSessionDelay(session: MonitorSession, millis: Long) {
        if (millis <= 0L) return
        withTimeoutOrNull(millis) { session.wake.receive() }
    }

    private suspend fun pollMonitorOnce(session: MonitorSession): MonitorPollOutcome {
        val instanceId = session.instance.instanceId
        val statusResult = runCatching { coordinator.getStatus(instanceId) }
        val runsResult = runCatching { coordinator.listRuns(instanceId) }
        val outcome = monitorPollOutcome(statusResult, runsResult)
        if (outcome == MonitorPollOutcome.AUTH_LOST) {
            // Auth loss wins over a partial success: one 401 means the token
            // is gone for every endpoint.
            session.recordFailure()
            markAuthLost(instanceId, formatPollErrors(statusResult, runsResult))
            return outcome
        }
        when (
            val evaluation = evaluateMonitorPoll(
                session.consecutiveFailures,
                statusResult,
                runsResult,
                POLL_FAILURES_BEFORE_DISCONNECT,
            )
        ) {
            is MonitorPollEvaluation.Unreachable -> {
                session.recordFailure()
                session.connectedRecorded = false
                // Keep the last known runs visible but clearly marked stale.
                session.stale.value = true
                if (evaluation.disconnected) {
                    session.status.value = CoordinatorStatus.DISCONNECTED
                }
                session.statusMessage.value = evaluation.message
                sessions.updateLink(instanceId.value) { previous ->
                    linkAfterProbeFailure(
                        previous,
                        evaluation.message,
                        System.currentTimeMillis(),
                        errorAfter = POLL_FAILURES_BEFORE_DISCONNECT,
                    )
                }
                return outcome
            }
            is MonitorPollEvaluation.Connected -> {
                session.recordSuccess()
                // Auth loss is terminal until Retry now / Re-pair (plan §4.2 rule 7):
                // a coincidental /status success must not clear it.
                if (!session.authLost.value) session.stale.value = false
                sessions.updateLink(instanceId.value) { linkAfterProbeSuccess(System.currentTimeMillis()) }
                if (!session.connectedRecorded) {
                    // Durable "last connected", once per connection episode.
                    session.connectedRecorded = true
                    runCatching { coordinator.recordDesktopConnected(instanceId, null) }
                }
                evaluation.status?.let { info ->
                    session.status.value = info.status
                    session.statusMessage.value = evaluation.warningMessage ?: info.errorMessage
                }
                evaluation.runs?.let { runs ->
                    session.runs.value = runs
                    NeedsYouBadgeStore.setCount(
                        instanceId.value,
                        runs.count { it.state == AgentRunState.NEEDS_YOU },
                    )
                    CompanionWidgetUpdater.refresh(widgetContext)
                    val fromList = runningStepsFromRuns(runs)
                    session.runningSteps.value = fromList
                    refreshRunningSteps(session, runs.filter { it.currentStep.isNullOrBlank() })
                }
            }
        }
        session.lastUpdated.value = System.currentTimeMillis()
        val openId = session.detailRunId
        if (openId != null) {
            runCatching {
                coordinator.getRunDetail(instanceId, openId)
            }.onSuccess { detail ->
                session.runDetail.value = detail
                if (detail.summary.state == AgentRunState.RUNNING) {
                    detail.currentStep?.takeIf { it.isNotBlank() }?.let { step ->
                        session.runningSteps.value = session.runningSteps.value + (openId to step)
                    }
                }
            }.onFailure { e ->
                session.statusMessage.value = describePollThrowable(e)
            }
        }
        return outcome
    }

    private suspend fun refreshRunningSteps(session: MonitorSession, runs: List<AgentRunSummary>) {
        val running = runs.filter { it.state == AgentRunState.RUNNING }.take(MAX_RUNNING_STEP_FETCHES)
        if (running.isEmpty()) return
        val steps = session.runningSteps.value.toMutableMap()
        for (run in running) {
            runCatching {
                coordinator.getRunDetail(session.instance.instanceId, run.runId)
            }.onSuccess { detail ->
                val step = detail.currentStep?.takeIf { it.isNotBlank() } ?: return@onSuccess
                steps[run.runId] = step
            }.onFailure { e ->
                session.statusMessage.value = describePollThrowable(e)
            }
        }
        session.runningSteps.value = steps
    }

    /**
     * One long-poll per held session (plan §4.2 rule 9). The cursor lives in
     * [NeedsYouOwnership], so closing a monitor and handing the desktop back to
     * the badge poller (and reopening it later) neither replays nor drops events.
     */
    private suspend fun needsYouLoop(session: MonitorSession) {
        val instanceId = session.instance.instanceId
        while (owns(session.instanceId)) {
            try {
                events.poll(coordinator, session.instance, NEEDS_YOU_WAIT_MS, NeedsYouOwner.MONITOR)
                session.notifySince = ownership.cursorFor(session.instanceId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (failure.isAuthLost()) {
                    // No point long-polling with a dead token; the monitor's
                    // Retry now / Re-pair restarts this loop.
                    markAuthLost(instanceId, describePollThrowable(failure))
                    return
                }
                delay(NEEDS_YOU_RETRY_DELAY_MS)
            }
        }
    }

    private companion object {
        const val POLL_FAILURES_BEFORE_DISCONNECT = 2
        const val MAX_RUNNING_STEP_FETCHES = 3
        const val NEEDS_YOU_WAIT_MS = 20_000L
        const val NEEDS_YOU_RETRY_DELAY_MS = 5_000L
    }
}
