package com.xdutsuay.chidori.coordinator.ui

import com.xdutsuay.chidori.R
import com.xdutsuay.chidori.coordinator.model.InstanceId
import com.xdutsuay.chidori.coordinator.model.PairedInstance
import com.xdutsuay.chidori.coordinator.model.PairingState
import com.xdutsuay.chidori.coordinator.pairing.PairingLink

/**
 * Where a pairing handshake started (plan §7 decision 5). Only [NEARBY] auto-opens
 * the monitor after a successful confirm; manual host:port entry and [LINK]
 * keep the pairing success banner on the hub instead (decision §7.5).
 */
enum class PairingOrigin {
    NEARBY,
    MANUAL,
    EXISTING,
    LINK,
}

/** Visible progression of the staged pairing sheet (plan §3.3, S2 + S6a). */
enum class PairingStage {
    CONTACTING,
    ENTER_CODE,
    VERIFYING,
    CONNECTED,
    CONFIRMING_LINK,
    FAILED;

    /** 1-based position for TalkBack; appended link stages keep the 4-step numbering intact. */
    val stepNumber: Int
        get() = when (this) {
            CONFIRMING_LINK -> 4
            FAILED -> 5
            else -> ordinal + 1
        }

    val labelRes: Int
        get() = when (this) {
            CONTACTING -> R.string.chidori_pairing_stage_contacting
            ENTER_CODE -> R.string.chidori_pairing_stage_enter_code
            VERIFYING -> R.string.chidori_pairing_stage_verifying
            CONNECTED -> R.string.chidori_pairing_stage_connected
            CONFIRMING_LINK -> R.string.pairing_link_stage_confirming
            FAILED -> R.string.pairing_link_stage_failed
        }
}

/** Expected length of the desktop's one-time pairing code (WIRE_CONTRACT.md §2.2). */
const val PAIRING_CODE_LENGTH = 6

data class PairingTarget(
    val instanceId: InstanceId,
    val displayName: String,
    val host: String,
    val port: Int,
    val origin: PairingOrigin,
) {
    val address: String get() = "$host:$port"
}

/** Modal sheet state; [PairingSheetState.Hidden] means no handshake is active. */
sealed interface PairingSheetState {
    data object Hidden : PairingSheetState

    data class Active(
        val stage: PairingStage,
        val target: PairingTarget,
        /** Optional `pairing_code_hint` from /pairing/begin (WIRE_CONTRACT.md §2.2). */
        val codeHint: String? = null,
        /** Inline code-entry error; a wrong/expired code never re-runs /pairing/begin. */
        val codeError: String? = null,
        val protocolVersion: String? = null,
        /** Parsed one-time link when this sheet was opened from paste/scan/deep link. */
        val link: PairingLink? = null,
        /** Inline reason on [PairingStage.FAILED], e.g. expired or already used. */
        val failureReason: String? = null,
    ) : PairingSheetState
}

fun PairingSheetState.start(target: PairingTarget): PairingSheetState.Active =
    PairingSheetState.Active(stage = PairingStage.CONTACTING, target = target)

/** S6a: parsed link -> CONFIRMING_LINK (POST /pairing/confirm in flight, no begin). */
fun PairingSheetState.startLink(link: PairingLink): PairingSheetState.Active =
    PairingSheetState.Active(
        stage = PairingStage.CONFIRMING_LINK,
        target = PairingTarget(
            instanceId = link.instanceId,
            displayName = link.displayName,
            host = link.host,
            port = link.port,
            origin = PairingOrigin.LINK,
        ),
        link = link,
    )

/** CONFIRMING_LINK -> CONNECTED (or FAILED with an honest inline reason). */
fun PairingSheetState.Active.linkConfirmSucceeded(protocolVersion: String? = null): PairingSheetState.Active =
    takeIf { stage == PairingStage.CONFIRMING_LINK }?.copy(
        stage = PairingStage.CONNECTED,
        failureReason = null,
        protocolVersion = protocolVersion?.takeIf { it.isNotBlank() },
    ) ?: this

fun PairingSheetState.Active.linkConfirmFailed(reason: String): PairingSheetState.Active =
    takeIf { stage == PairingStage.CONFIRMING_LINK }?.copy(
        stage = PairingStage.FAILED,
        failureReason = reason,
        protocolVersion = null,
    ) ?: this

/** CONTACTING -> ENTER_CODE; the hint is descriptive text, never the code itself. */
fun PairingSheetState.Active.beginSucceeded(codeHint: String?): PairingSheetState.Active =
    takeIf { stage == PairingStage.CONTACTING }?.copy(
        stage = PairingStage.ENTER_CODE,
        codeHint = codeHint?.trim()?.takeIf { it.isNotBlank() },
        codeError = null,
    ) ?: this

/** ENTER_CODE -> VERIFYING (clears the previous inline error). */
fun PairingSheetState.Active.confirmStarted(): PairingSheetState.Active =
    takeIf { stage == PairingStage.ENTER_CODE }?.copy(
        stage = PairingStage.VERIFYING,
        codeError = null,
    ) ?: this

/** VERIFYING -> ENTER_CODE with an inline reason so the user can retry the code. */
fun PairingSheetState.Active.confirmFailed(reason: String): PairingSheetState.Active =
    takeIf { stage == PairingStage.VERIFYING }?.copy(
        stage = PairingStage.ENTER_CODE,
        codeError = reason,
    ) ?: this

/** VERIFYING -> CONNECTED, the short visible success beat before dismissal. */
fun PairingSheetState.Active.confirmSucceeded(protocolVersion: String? = null): PairingSheetState.Active =
    takeIf { stage == PairingStage.VERIFYING }?.copy(
        stage = PairingStage.CONNECTED,
        codeError = null,
        protocolVersion = protocolVersion?.takeIf { it.isNotBlank() },
    ) ?: this

/** Plan §7 decision 5: auto-open only when pairing started from the Nearby list. */
fun shouldAutoOpenMonitor(origin: PairingOrigin): Boolean = origin == PairingOrigin.NEARBY

/** Manual and re-pair flows stay on the hub and show the existing success banner. */
fun shouldShowPairingSuccessBanner(origin: PairingOrigin): Boolean =
    !shouldAutoOpenMonitor(origin)

/** Digits-only, at most [PAIRING_CODE_LENGTH] characters. */
fun normalizePairingCode(input: String): String =
    input.filter { it.isDigit() }.take(PAIRING_CODE_LENGTH)

fun shouldAutoSubmitPairingCode(code: String): Boolean =
    code.length == PAIRING_CODE_LENGTH

/**
 * A stored PAIRING_IN_PROGRESS row with no active sheet driving it is a dead
 * end (dismissing the code dialog or relaunching the app used to leave only
 * Unpair). Offer a fresh code handshake and a clean cancel, both via the
 * existing wire contract (no new endpoints).
 */
data class PairingRecovery(
    val canResume: Boolean = false,
    val canCancel: Boolean = false,
) {
    val isAvailable: Boolean get() = canResume || canCancel
}

fun pairingRecoveryFor(
    paired: PairedInstance?,
    activePairingFor: InstanceId? = null,
): PairingRecovery = if (
    paired != null &&
    paired.pairingState == PairingState.PAIRING_IN_PROGRESS &&
    paired.instanceId != activePairingFor
) {
    PairingRecovery(canResume = true, canCancel = true)
} else {
    PairingRecovery()
}
