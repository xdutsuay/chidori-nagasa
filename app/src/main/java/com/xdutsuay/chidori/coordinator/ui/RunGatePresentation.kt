package com.xdutsuay.chidori.coordinator.ui

import com.xdutsuay.chidori.R
import com.xdutsuay.chidori.coordinator.model.AgentRunDetail
import com.xdutsuay.chidori.coordinator.model.AgentRunSummary
import com.xdutsuay.chidori.coordinator.model.ApplyEditsResult
import com.xdutsuay.chidori.coordinator.model.RunPR

/**
 * Pure presentation logic for the phone-side run gate (P0-3) and local copy
 * actions (P2-3). Everything here derives from fields already present on the
 * companion wire; no new endpoint, wire field or fabricated edit is involved.
 */

/** Labeled context lines shown before the user can approve/reject a gate. */
enum class GateContextLabel(val labelRes: Int) {
    REASON(R.string.chidori_run_gate_reason),
    STEP(R.string.chidori_run_gate_step),
    WORKFLOW_RUN_ID(R.string.chidori_run_gate_workflow_id),
    RUN_ID(R.string.chidori_run_gate_run_id),
    BRANCH(R.string.chidori_run_gate_branch),
    PR(R.string.chidori_run_gate_pr),
    PR_URL(R.string.chidori_run_gate_pr_url),
    CHECKS(R.string.chidori_run_gate_checks),
    CHECKS_URL(R.string.chidori_run_gate_checks_url),
}

data class GateContextLine(
    val label: GateContextLabel,
    val value: String,
)

/** The four destructive-ish gate decisions that require an explicit confirm step. */
enum class GateAction(
    val titleRes: Int,
    val bodyRes: Int,
    val confirmRes: Int,
) {
    APPROVE_GATE(
        R.string.chidori_run_confirm_approve_title,
        R.string.chidori_run_confirm_approve_body,
        R.string.chidori_run_approve,
    ),
    REJECT_GATE(
        R.string.chidori_run_confirm_reject_title,
        R.string.chidori_run_confirm_reject_body,
        R.string.chidori_run_reject,
    ),
    ACCEPT_EDITS(
        R.string.chidori_run_confirm_accept_edits_title,
        R.string.chidori_run_confirm_accept_edits_body,
        R.string.chidori_run_accept_edits,
    ),
    REJECT_EDITS(
        R.string.chidori_run_confirm_reject_edits_title,
        R.string.chidori_run_confirm_reject_edits_body,
        R.string.chidori_run_reject_edits,
    ),
}

/** Copyable identifiers on a run card / gate dialog, in menu order. */
enum class RunCopyField(val labelRes: Int) {
    BRANCH(R.string.chidori_copy_branch),
    PR_URL(R.string.chidori_copy_pr_url),
    RUN_ID(R.string.chidori_copy_run_id),
    WORKFLOW_RUN_ID(R.string.chidori_copy_workflow_run_id),
}

data class RunCopyPayload(
    val field: RunCopyField,
    val value: String,
)

data class RunPrLabelParts(
    val number: String?,
    val state: String,
    val checksStatus: String?,
)

/** Counts and paths from POST /runs/{id}/edits/accept, surfaced in the UI. */
data class EditsResultSummary(
    val applied: List<String>,
    val failed: List<String>,
) {
    val appliedCount: Int get() = applied.size
    val failedCount: Int get() = failed.size
    val isEmpty: Boolean get() = applied.isEmpty() && failed.isEmpty()
}

/** Pure PR label parts shared by run rows and gate context. */
fun runPrLabelParts(pr: RunPR): RunPrLabelParts = RunPrLabelParts(
    number = pr.number?.let { "#$it" },
    state = pr.state.ifBlank { "pr" },
    checksStatus = pr.checksStatus?.takeIf { it.isNotBlank() },
)

/**
 * Context the user sees before deciding on a `needs_you` gate. Blank/absent
 * wire fields are omitted rather than shown as empty labels.
 */
fun gateContextLines(detail: AgentRunDetail): List<GateContextLine> {
    val summary = detail.summary
    val lines = mutableListOf<GateContextLine>()
    fun add(label: GateContextLabel, raw: String?) {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return
        lines += GateContextLine(label, value)
    }
    add(GateContextLabel.REASON, summary.reason)
    add(GateContextLabel.STEP, detail.currentStep ?: summary.currentStep)
    add(GateContextLabel.WORKFLOW_RUN_ID, summary.workflowRunId)
    add(GateContextLabel.RUN_ID, summary.runId)
    add(GateContextLabel.BRANCH, summary.branch)
    summary.pr?.let { pr ->
        val parts = runPrLabelParts(pr)
        val prValue = buildString {
            if (parts.number != null) append(parts.number).append(" \u00B7 ")
            append(parts.state)
        }
        lines += GateContextLine(GateContextLabel.PR, prValue)
        add(GateContextLabel.PR_URL, pr.url)
        add(GateContextLabel.CHECKS, parts.checksStatus)
        add(GateContextLabel.CHECKS_URL, pr.checksUrl)
    }
    return lines
}

/** Copy payloads available for one run; blank/absent fields are omitted. */
fun runCopyPayloads(summary: AgentRunSummary): List<RunCopyPayload> {
    val payloads = mutableListOf<RunCopyPayload>()
    fun add(field: RunCopyField, raw: String?) {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return
        payloads += RunCopyPayload(field, value)
    }
    add(RunCopyField.BRANCH, summary.branch)
    add(RunCopyField.PR_URL, summary.pr?.url)
    add(RunCopyField.RUN_ID, summary.runId)
    add(RunCopyField.WORKFLOW_RUN_ID, summary.workflowRunId)
    return payloads
}

/** Faithfully carries applied/failed from the accept-edits response to the UI. */
fun summarizeApplyEdits(result: ApplyEditsResult): EditsResultSummary =
    EditsResultSummary(applied = result.applied, failed = result.failed)
