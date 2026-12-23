package com.xdutsuay.chidori.coordinator.model

/**
 * Shared wire-contract data models for talking to a `lclreason` desktop
 * instance's Inference Coordinator. See CHIDORI_PROTOCOL.md §2 before
 * changing anything in this file — these shapes are the contract, not
 * internal implementation detail.
 */

/** Semver-ish protocol version, e.g. "1.2.0". Negotiated per protocol §2.3. */
@JvmInline
value class ProtocolVersion(val value: String) {
    companion object {
        /** Highest wire-contract version this client currently supports. */
        val CURRENT = ProtocolVersion("1.2.0")

        /** Default companion listen port (protocol 1.2.0) — IDE stays on 8080. */
        const val DEFAULT_COMPANION_PORT = 8027
    }
}

/** Reply to GET /version (protocol §2.3): what the desktop can speak. */
data class ProtocolOffer(
    val recommended: ProtocolVersion,
    val supported: List<ProtocolVersion> = emptyList(),
)

/** How this app's protocol version relates to a desktop's [ProtocolOffer] (protocol §2.3). */
enum class ProtocolCompatibility {
    /** The desktop lists our version in `supported`. */
    SUPPORTED,

    /** The desktop answered with versions that exclude ours: show "update required". */
    UNSUPPORTED,

    /**
     * An older desktop that only sent `recommended`. Degrade gracefully
     * (protocol §2.3) and never claim a mismatch we can't prove.
     */
    UNKNOWN,
}

/**
 * Pure compatibility decision for version negotiation. An empty `supported`
 * list means the desktop predates the field, so [ProtocolCompatibility.UNKNOWN]
 * rather than a false "unsupported".
 */
fun protocolCompatibility(
    offer: ProtocolOffer,
    client: ProtocolVersion = ProtocolVersion.CURRENT,
): ProtocolCompatibility = when {
    offer.supported.isEmpty() -> ProtocolCompatibility.UNKNOWN
    offer.supported.any { it.value == client.value } -> ProtocolCompatibility.SUPPORTED
    else -> ProtocolCompatibility.UNSUPPORTED
}

/** Stable identifier for one running `lclreason` desktop instance (protocol §2.2). */
@JvmInline
value class InstanceId(val value: String)

/**
 * An instance discovered on the LAN but not yet paired with. Produced by
 * `discovery.InstanceDiscovery`, consumed by `pairing.PairingManager`.
 */
data class DiscoveredInstance(
    val instanceId: InstanceId,
    val displayName: String,
    val host: String,
    val port: Int,
    val protocolVersion: ProtocolVersion,
    val pairingRequired: Boolean,
)

/** A manually-entered fallback target, before discovery/pairing resolves an instanceId. */
data class ManualEndpoint(
    val host: String,
    val port: Int,
)

enum class PairingState {
    NOT_PAIRED,
    PAIRING_IN_PROGRESS,
    PAIRED,
    REVOKED,
    /** instanceId changed since last pairing — protocol §2.2 requires re-pairing, not silent trust. */
    REQUIRES_REPAIR,
}

data class PairedInstance(
    val instanceId: InstanceId,
    val displayName: String,
    val lastKnownHost: String,
    val lastKnownPort: Int,
    val pairingState: PairingState,
    /** Node mode is opt-in and off by default per protocol §2.5. */
    val nodeModeEnabled: Boolean = false,
    /** When this desktop was first paired; ordering fallback for the active selection. */
    val pairedAtEpochMillis: Long = 0L,
    /** Last successful probe/monitor/chat contact (durable, M2). */
    val lastSeenAtEpochMillis: Long? = null,
    /** Last successful monitor/chat connection (durable, M2). */
    val lastConnectedAtEpochMillis: Long? = null,
    /** Protocol version the desktop last reported (durable, M2). */
    val lastProtocolVersion: String? = null,
    /** Last time the user monitored/chatted with this desktop; drives the active selection. */
    val lastUsedAtEpochMillis: Long? = null,
)

/**
 * The desktop new chat, node offering and the hub's "Ask desktop" action
 * default to (MULTI-DESKTOP-COMPANION-PLAN §2.4): the last used desktop wins,
 * and a row that has never been used falls back to most-recently paired. Null
 * when nothing is paired. Derived rather than stored, so unpairing the active
 * desktop moves the selection automatically and no second source can drift.
 */
fun resolveActiveDesktop(paired: List<PairedInstance>): PairedInstance? =
    paired.maxByOrNull { it.lastUsedAtEpochMillis ?: it.pairedAtEpochMillis }

enum class CoordinatorConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    /** protocol_version mismatch the client can't speak — protocol §2.3. */
    UNSUPPORTED_VERSION,
    /**
     * The desktop answered 401/403: the stored pairing token expired or was
     * revoked. Retrying cannot help; the user must re-pair (protocol §2.2).
     */
    AUTH_LOST,
}

enum class CoordinatorStatus {
    IDLE,
    RUNNING,
    ERROR,
    /** Phone cannot reach the desktop monitor endpoints (PRD §6.3 / U7). */
    DISCONNECTED,
}

/** Snapshot from GET /coordinator/status (includes optional error_message). */
data class CoordinatorStatusInfo(
    val status: CoordinatorStatus,
    val errorMessage: String? = null,
)

/** chidori's four AI reasoning modes, mirrored from the lclreason desktop app. */
enum class AgentMode {
    ASK,
    AGENT,
    PLAN,
    DEBUG,
}

enum class AgentRunState {
    RUNNING,
    COMPLETED,
    FAILED,
    /**
     * Desktop is blocked waiting on the user (KMA-288) — a needs_you run
     * must never render as merely RUNNING (desktop board made the same
     * distinction).
     */
    NEEDS_YOU,
}

/**
 * PR-axis snapshot on a run summary (KMA-288). Independent of lifecycle
 * state. [state] is the wire token: none|draft|open|merged|closed.
 */
data class RunPR(
    val state: String,
    val number: Int? = null,
    val url: String? = null,
    val checksStatus: String? = null,
    val checksUrl: String? = null,
)

data class AgentRunSummary(
    val runId: String,
    val mode: AgentMode,
    val startedAtEpochMillis: Long,
    val state: AgentRunState,
    /** Live step when state is RUNNING (optional wire field). */
    val currentStep: String? = null,
    /** Why the run ended this way (e.g. needs_you reason); omitted → null. */
    val reason: String? = null,
    /** Git branch label when the desktop sets one (KMA-288); omitted → null. */
    val branch: String? = null,
    /** PR-axis snapshot when present on the wire (KMA-288); omitted → null. */
    val pr: RunPR? = null,
    /**
     * Workflow-engine run id when this companion run is tied to a paused
     * approval_gate (KMA-288). Distinct from [runId]; gate approve/reject
     * must send this as `workflow_run_id`. Omitted → null.
     */
    val workflowRunId: String? = null,
)

data class AgentRunDetail(
    val summary: AgentRunSummary,
    val currentStep: String?,
    /** Tail of the run's log output — read-only, protocol §2.4 (v1 has no control actions). */
    val logTail: List<String>,
)

/** One proposed file edit — matches desktop `agent.ProposedEdit` / ApplyEditsRequest. */
data class ProposedEdit(
    val path: String,
    val kind: String = "write_file",
    val after: String = "",
    val before: String = "",
    val id: String? = null,
    val summary: String? = null,
)

/** Body for POST /runs/{id}/edits/accept|reject (IDE ApplyEditsRequest shape). */
data class ApplyEditsRequest(
    val edits: List<ProposedEdit>,
    val sessionId: String? = null,
)

/** Response from POST /runs/{id}/edits/accept. */
data class ApplyEditsResult(
    val applied: List<String>,
    val failed: List<String>,
)

/** One run-state event from GET /notifications (KMA-288). [state] carries
 * the raw wire token ("running"|"completed"|"failed"|"needs_you" —
 * internal/api/chidori_contract.go), not a mapped enum. */
data class CompanionNotificationEvent(
    val id: Long,
    val runId: String,
    val state: String,
    val reason: String,
    val ts: Long,
)

/** One page of GET /notifications (KMA-288). [cursor] is the new since-cursor:
 * the highest delivered event id, unchanged when the page is empty — so
 * callers may blindly assign `since = cursor` after every response. */
data class NotificationsPage(
    val events: List<CompanionNotificationEvent>,
    val cursor: Long,
)

/** One message in a chat routed through the desktop's attached local/remote LLM (protocol §2.4). */
data class RemoteChatMessage(
    val id: String,
    val fromUser: Boolean,
    val text: String,
    val sentAtEpochMillis: Long,
)
