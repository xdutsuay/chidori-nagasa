package com.xdutsuay.chidori.coordinator.ui

import com.xdutsuay.chidori.coordinator.model.AgentMode
import com.xdutsuay.chidori.coordinator.model.AgentRunDetail
import com.xdutsuay.chidori.coordinator.model.AgentRunState
import com.xdutsuay.chidori.coordinator.model.AgentRunSummary
import com.xdutsuay.chidori.coordinator.model.ApplyEditsResult
import com.xdutsuay.chidori.coordinator.model.RunPR
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure coverage for P0-3 gate context/result summarization and P2-3 clipboard
 * payload selection. No Compose or Android runtime required.
 */
class RunGatePresentationTest {

    private fun summary(
        runId: String = "companion-run-1",
        workflowRunId: String? = "wf-engine-7",
        reason: String? = "Awaiting approval to merge",
        currentStep: String? = "Waiting on approval gate",
        branch: String? = "feat/kma-288",
        pr: RunPR? = RunPR(
            state = "open",
            number = 42,
            url = "https://github.com/org/repo/pull/42",
            checksStatus = "pending",
            checksUrl = "https://github.com/org/repo/pull/42/checks",
        ),
    ) = AgentRunSummary(
        runId = runId,
        mode = AgentMode.AGENT,
        startedAtEpochMillis = 0L,
        state = AgentRunState.NEEDS_YOU,
        currentStep = currentStep,
        reason = reason,
        branch = branch,
        pr = pr,
        workflowRunId = workflowRunId,
    )

    @Test
    fun `gateContextLines renders every present wire field in stable order`() {
        val detail = AgentRunDetail(
            summary = summary(),
            currentStep = "Waiting on approval gate",
            logTail = listOf("last log line"),
        )

        assertEquals(
            listOf(
                GateContextLine(GateContextLabel.REASON, "Awaiting approval to merge"),
                GateContextLine(GateContextLabel.STEP, "Waiting on approval gate"),
                GateContextLine(GateContextLabel.WORKFLOW_RUN_ID, "wf-engine-7"),
                GateContextLine(GateContextLabel.RUN_ID, "companion-run-1"),
                GateContextLine(GateContextLabel.BRANCH, "feat/kma-288"),
                GateContextLine(GateContextLabel.PR, "#42 \u00B7 open"),
                GateContextLine(GateContextLabel.PR_URL, "https://github.com/org/repo/pull/42"),
                GateContextLine(GateContextLabel.CHECKS, "pending"),
                GateContextLine(GateContextLabel.CHECKS_URL, "https://github.com/org/repo/pull/42/checks"),
            ),
            gateContextLines(detail),
        )
    }

    @Test
    fun `gateContextLines omits blank and absent fields`() {
        val detail = AgentRunDetail(
            summary = summary(
                workflowRunId = null,
                reason = "   ",
                currentStep = null,
                branch = "",
                pr = RunPR(state = "none", url = "  ", checksStatus = null, checksUrl = null),
            ),
            currentStep = null,
            logTail = emptyList(),
        )

        assertEquals(
            listOf(
                GateContextLine(GateContextLabel.RUN_ID, "companion-run-1"),
                GateContextLine(GateContextLabel.PR, "none"),
            ),
            gateContextLines(detail),
        )
    }

    @Test
    fun `gateContextLines falls back to summary currentStep`() {
        val detail = AgentRunDetail(summary = summary(), currentStep = null, logTail = emptyList())

        assertEquals(
            GateContextLine(GateContextLabel.STEP, "Waiting on approval gate"),
            gateContextLines(detail).first { it.label == GateContextLabel.STEP },
        )
    }

    @Test
    fun `runPrLabelParts handles numbered unnumbered blank state and checks`() {
        val numbered = runPrLabelParts(RunPR(state = "open", number = 42, checksStatus = "pending"))
        assertEquals("#42", numbered.number)
        assertEquals("open", numbered.state)
        assertEquals("pending", numbered.checksStatus)

        val unnumbered = runPrLabelParts(RunPR(state = "  ", checksStatus = "  "))
        assertNull(unnumbered.number)
        assertEquals("pr", unnumbered.state)
        assertNull(unnumbered.checksStatus)
    }

    @Test
    fun `runCopyPayloads selects branch pr url run id and workflow run id`() {
        assertEquals(
            listOf(
                RunCopyPayload(RunCopyField.BRANCH, "feat/kma-288"),
                RunCopyPayload(RunCopyField.PR_URL, "https://github.com/org/repo/pull/42"),
                RunCopyPayload(RunCopyField.RUN_ID, "companion-run-1"),
                RunCopyPayload(RunCopyField.WORKFLOW_RUN_ID, "wf-engine-7"),
            ),
            runCopyPayloads(summary()),
        )
    }

    @Test
    fun `runCopyPayloads skips blank values and never fabricates identifiers`() {
        val bare = summary(
            workflowRunId = "  ",
            branch = null,
            pr = RunPR(state = "draft", url = null),
        )
        assertEquals(
            listOf(RunCopyPayload(RunCopyField.RUN_ID, "companion-run-1")),
            runCopyPayloads(bare),
        )
    }

    @Test
    fun `summarizeApplyEdits carries applied and failed without fabrication`() {
        val empty = summarizeApplyEdits(ApplyEditsResult(emptyList(), emptyList()))
        assertTrue(empty.isEmpty)
        assertEquals(0, empty.appliedCount)
        assertEquals(0, empty.failedCount)

        val result = summarizeApplyEdits(
            ApplyEditsResult(
                applied = listOf("a.txt"),
                failed = listOf("b.txt: boom"),
            ),
        )
        assertFalse(result.isEmpty)
        assertEquals(1, result.appliedCount)
        assertEquals(1, result.failedCount)
        assertEquals(listOf("a.txt"), result.applied)
        assertEquals(listOf("b.txt: boom"), result.failed)
    }
}
