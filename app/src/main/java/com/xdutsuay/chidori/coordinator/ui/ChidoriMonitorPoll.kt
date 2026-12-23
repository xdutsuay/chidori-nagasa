package com.xdutsuay.chidori.coordinator.ui

import com.xdutsuay.chidori.coordinator.model.AgentRunSummary
import com.xdutsuay.chidori.coordinator.model.CoordinatorStatusInfo
import com.xdutsuay.chidori.coordinator.transport.CoordinatorHttpException
import com.xdutsuay.chidori.coordinator.transport.isAuthLost

/**
 * Pure poll-evaluation helpers for the coordinator monitor (PRD §6.3 / KMA-128).
 * Extracted so disconnect/recovery logic is unit-testable without a ViewModel.
 */
internal sealed interface MonitorPollEvaluation {
    /** Both status and runs endpoints failed — increment toward DISCONNECTED. */
    data class Unreachable(
        val consecutiveFailures: Int,
        val disconnected: Boolean,
        val message: String,
    ) : MonitorPollEvaluation

    /** At least one poll succeeded — reset failure counter and apply fresh data. */
    data class Connected(
        val status: CoordinatorStatusInfo?,
        val runs: List<AgentRunSummary>?,
        val warningMessage: String?,
    ) : MonitorPollEvaluation
}

/**
 * What a monitor poll means for the reconnect loop:
 * - [SUCCESS]: at least one endpoint answered and nothing said the token is dead.
 * - [RETRYABLE_FAILURE]: network/server problem; back off and retry.
 * - [AUTH_LOST]: a 401/403 anywhere; stop retrying and show Re-pair.
 */
enum class MonitorPollOutcome { SUCCESS, RETRYABLE_FAILURE, AUTH_LOST }

internal fun monitorPollOutcome(
    statusResult: Result<CoordinatorStatusInfo>,
    runsResult: Result<List<AgentRunSummary>>,
): MonitorPollOutcome {
    val failures = listOfNotNull(statusResult.exceptionOrNull(), runsResult.exceptionOrNull())
    return when {
        failures.any { it.isAuthLost() } -> MonitorPollOutcome.AUTH_LOST
        failures.isEmpty() -> MonitorPollOutcome.SUCCESS
        else -> MonitorPollOutcome.RETRYABLE_FAILURE
    }
}

internal fun evaluateMonitorPoll(
    consecutiveFailures: Int,
    statusResult: Result<CoordinatorStatusInfo>,
    runsResult: Result<List<AgentRunSummary>>,
    disconnectAfter: Int,
): MonitorPollEvaluation {
    val statusUnreachable = statusResult.isFailure
    val runsUnreachable = runsResult.isFailure
    if (statusUnreachable && runsUnreachable) {
        val next = consecutiveFailures + 1
        return MonitorPollEvaluation.Unreachable(
            consecutiveFailures = next,
            disconnected = next >= disconnectAfter,
            message = formatPollErrors(statusResult, runsResult),
        )
    }
    return MonitorPollEvaluation.Connected(
        status = statusResult.getOrNull(),
        runs = runsResult.getOrNull(),
        warningMessage = partialPollWarning(statusResult, runsResult),
    )
}

internal fun formatPollErrors(
    statusResult: Result<CoordinatorStatusInfo>,
    runsResult: Result<List<AgentRunSummary>>,
): String = listOfNotNull(
    statusResult.exceptionOrNull()?.let(::describePollThrowable),
    runsResult.exceptionOrNull()?.let(::describePollThrowable),
).joinToString(" · ").ifBlank { "Can't reach the desktop" }

internal fun partialPollWarning(
    statusResult: Result<CoordinatorStatusInfo>,
    runsResult: Result<List<AgentRunSummary>>,
): String? = when {
    statusResult.isFailure -> statusResult.exceptionOrNull()?.let(::describePollThrowable)
    runsResult.isFailure -> runsResult.exceptionOrNull()?.let(::describePollThrowable)
    else -> null
}

internal fun runningStepsFromRuns(runs: List<AgentRunSummary>): Map<String, String> =
    runs.mapNotNull { run ->
        run.currentStep?.takeIf { it.isNotBlank() }?.let { run.runId to it }
    }.toMap()

internal fun describePollThrowable(t: Throwable): String = when {
    // HTTP failures already say what failed; the exception class name is
    // developer noise on screen. 401/403 get the user-facing re-pair wording.
    t is CoordinatorHttpException && t.isAuthLost -> "Pairing expired or revoked (HTTP ${t.code})"
    t is CoordinatorHttpException -> t.message ?: "Desktop error (HTTP ${t.code})"
    t.message != null -> "${t.javaClass.simpleName}: ${t.message}"
    else -> t.javaClass.simpleName
}
