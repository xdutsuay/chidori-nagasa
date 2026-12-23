package com.xdutsuay.chidori.coordinator.ui

import com.xdutsuay.chidori.coordinator.model.AgentMode
import com.xdutsuay.chidori.coordinator.model.AgentRunState
import com.xdutsuay.chidori.coordinator.model.AgentRunSummary
import com.xdutsuay.chidori.coordinator.model.CoordinatorStatus
import com.xdutsuay.chidori.coordinator.model.CoordinatorStatusInfo
import com.xdutsuay.chidori.coordinator.transport.CoordinatorHttpException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class ChidoriMonitorPollTest {

    @Test
    fun `both endpoints fail increments toward disconnect`() {
        val statusResult = Result.failure<CoordinatorStatusInfo>(IOException("timeout"))
        val runsResult = Result.failure<List<AgentRunSummary>>(IOException("reset"))

        val first = evaluateMonitorPoll(0, statusResult, runsResult, disconnectAfter = 2)
        assertTrue(first is MonitorPollEvaluation.Unreachable)
        first as MonitorPollEvaluation.Unreachable
        assertEquals(1, first.consecutiveFailures)
        assertFalse(first.disconnected)
        assertTrue(first.message.contains("timeout"))
        assertTrue(first.message.contains("reset"))

        val second = evaluateMonitorPoll(1, statusResult, runsResult, disconnectAfter = 2)
        assertTrue(second is MonitorPollEvaluation.Unreachable)
        second as MonitorPollEvaluation.Unreachable
        assertEquals(2, second.consecutiveFailures)
        assertTrue(second.disconnected)
    }

    @Test
    fun `one endpoint succeeding resets and applies data`() {
        val status = CoordinatorStatusInfo(CoordinatorStatus.RUNNING, null)

        val evaluation = evaluateMonitorPoll(
            consecutiveFailures = 3,
            statusResult = Result.success(status),
            runsResult = Result.failure(IOException("runs down")),
            disconnectAfter = 2,
        )

        assertTrue(evaluation is MonitorPollEvaluation.Connected)
        evaluation as MonitorPollEvaluation.Connected
        assertEquals(status, evaluation.status)
        assertEquals(null, evaluation.runs)
        assertTrue(evaluation.warningMessage!!.contains("runs down"))
    }

    @Test
    fun `runningStepsFromRuns picks non-blank current steps`() {
        val runs = listOf(
            AgentRunSummary("a", AgentMode.ASK, 0L, AgentRunState.RUNNING, "Step A"),
            AgentRunSummary("b", AgentMode.PLAN, 0L, AgentRunState.COMPLETED, ""),
            AgentRunSummary("c", AgentMode.DEBUG, 0L, AgentRunState.RUNNING, null),
        )

        assertEquals(mapOf("a" to "Step A"), runningStepsFromRuns(runs))
    }

    @Test
    fun `formatPollErrors joins status and runs failures`() {
        val msg = formatPollErrors(
            Result.failure(IOException("timeout")),
            Result.failure(IOException("reset")),
        )
        assertEquals("IOException: timeout · IOException: reset", msg)
    }

    @Test
    fun `http failures are described without the exception class name`() {
        assertEquals(
            "Pairing expired or revoked (HTTP 401)",
            describePollThrowable(CoordinatorHttpException(401, "GET /version → HTTP 401")),
        )
        assertEquals(
            "GET /runs → HTTP 503",
            describePollThrowable(CoordinatorHttpException(503, "GET /runs → HTTP 503")),
        )
        // Non-HTTP throwables keep the type name: it is the only context they have.
        assertEquals("IOException: timeout", describePollThrowable(IOException("timeout")))
    }

    @Test
    fun `a clean poll is success and a plain IO failure is retryable`() {
        val status = CoordinatorStatusInfo(CoordinatorStatus.IDLE, null)

        assertEquals(
            MonitorPollOutcome.SUCCESS,
            monitorPollOutcome(Result.success(status), Result.success(emptyList())),
        )
        assertEquals(
            MonitorPollOutcome.RETRYABLE_FAILURE,
            monitorPollOutcome(
                Result.failure(IOException("timeout")),
                Result.failure(IOException("reset")),
            ),
        )
        // Partial success with a network failure still backs off.
        assertEquals(
            MonitorPollOutcome.RETRYABLE_FAILURE,
            monitorPollOutcome(Result.success(status), Result.failure(IOException("runs down"))),
        )
    }

    @Test
    fun `401 or 403 on either endpoint is auth lost, even next to a success`() {
        val status = CoordinatorStatusInfo(CoordinatorStatus.IDLE, null)

        assertEquals(
            MonitorPollOutcome.AUTH_LOST,
            monitorPollOutcome(
                Result.failure(CoordinatorHttpException(401, "GET /coordinator/status → HTTP 401")),
                Result.failure(CoordinatorHttpException(401, "GET /runs → HTTP 401")),
            ),
        )
        assertEquals(
            MonitorPollOutcome.AUTH_LOST,
            monitorPollOutcome(
                Result.success(status),
                Result.failure(CoordinatorHttpException(403, "GET /runs → HTTP 403")),
            ),
        )
        // A 5xx is not an auth problem.
        assertEquals(
            MonitorPollOutcome.RETRYABLE_FAILURE,
            monitorPollOutcome(
                Result.failure(CoordinatorHttpException(503, "GET /coordinator/status → HTTP 503")),
                Result.failure(IOException("reset")),
            ),
        )
    }
}
