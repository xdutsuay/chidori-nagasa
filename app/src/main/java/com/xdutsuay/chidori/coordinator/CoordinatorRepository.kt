package com.xdutsuay.chidori.coordinator

import android.content.Context
import com.xdutsuay.chidori.coordinator.discovery.DiscoveryState
import com.xdutsuay.chidori.coordinator.discovery.InstanceDiscovery
import com.xdutsuay.chidori.coordinator.discovery.NsdInstanceDiscovery
import com.xdutsuay.chidori.coordinator.model.AgentRunDetail
import com.xdutsuay.chidori.coordinator.model.AgentRunSummary
import com.xdutsuay.chidori.coordinator.model.ApplyEditsRequest
import com.xdutsuay.chidori.coordinator.model.ApplyEditsResult
import com.xdutsuay.chidori.coordinator.model.CoordinatorConnectionState
import com.xdutsuay.chidori.coordinator.model.CoordinatorStatusInfo
import com.xdutsuay.chidori.coordinator.model.DiscoveredInstance
import com.xdutsuay.chidori.coordinator.model.InstanceId
import com.xdutsuay.chidori.coordinator.model.NotificationsPage
import com.xdutsuay.chidori.coordinator.model.ManualEndpoint
import com.xdutsuay.chidori.coordinator.model.PairedInstance
import com.xdutsuay.chidori.coordinator.model.ProtocolOffer
import com.xdutsuay.chidori.coordinator.model.ProtocolVersion
import com.xdutsuay.chidori.coordinator.model.RemoteChatMessage
import com.xdutsuay.chidori.coordinator.model.resolveActiveDesktop
import com.xdutsuay.chidori.coordinator.node.DefaultNodeRegistrationCapability
import com.xdutsuay.chidori.coordinator.node.NodeRegistrationCapability
import com.xdutsuay.chidori.coordinator.pairing.PairedInstanceStore
import com.xdutsuay.chidori.coordinator.pairing.PairingAttemptResult
import com.xdutsuay.chidori.coordinator.pairing.PairingLink
import com.xdutsuay.chidori.coordinator.pairing.PairingManager
import com.xdutsuay.chidori.coordinator.pairing.PairingManagerImpl
import com.xdutsuay.chidori.coordinator.pairing.PairingSecretKeys
import com.xdutsuay.chidori.coordinator.pairing.RoomPairedInstanceStore
import com.xdutsuay.chidori.coordinator.pairing.data.CoordinatorDatabase
import com.xdutsuay.chidori.coordinator.pairing.data.DEFAULT_REMOTE_CHAT_SESSION_ID
import com.xdutsuay.chidori.coordinator.pairing.data.REMOTE_CHAT_HISTORY_ROW_LIMIT
import com.xdutsuay.chidori.coordinator.pairing.data.RemoteChatDao
import com.xdutsuay.chidori.coordinator.pairing.data.toEntity
import com.xdutsuay.chidori.coordinator.pairing.data.toRemoteChatMessage
import com.xdutsuay.chidori.coordinator.transport.CoordinatorApi
import com.xdutsuay.chidori.coordinator.transport.OkHttpCoordinatorApi
import com.xdutsuay.chidori.secrets.AndroidKeystoreSecretStore
import com.xdutsuay.chidori.secrets.SecretStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map

/**
 * Single entry point for everything in `net/coordinator` (protocol §3.4:
 * "UI code never constructs coordinator requests directly"). UI/ViewModel
 * code should only ever talk to this class, never to `discovery`,
 * `pairing`, `transport`, or `node` types directly.
 *
 * Backed by real (not stub) discovery/pairing/transport implementations as
 * of this draft, written against WIRE_CONTRACT.md — an unreconciled draft
 * of the actual `lclreason` API (see that file). This is not build-verified
 * in the environment it was written in (no Android/NDK toolchain
 * available); confirm it compiles and exercise it against a real
 * `lclreason` instance before trusting it, per CHIDORI_PROTOCOL.md §3.1's
 * merge gates.
 */
class CoordinatorRepository(context: Context) : CoordinatorMonitorSource {

    private val appContext = context.applicationContext

    private val discovery: InstanceDiscovery = NsdInstanceDiscovery(appContext)

    /**
     * Bearer tokens (Keystore-backed on Android) live outside Room; the
     * coordinator database only keeps instance metadata.
     */
    private val secretStore: SecretStore = AndroidKeystoreSecretStore.create(appContext)

    private val coordinatorDb: CoordinatorDatabase = CoordinatorDatabase.getInstance(appContext, secretStore)

    private val pairedInstanceStore: PairedInstanceStore = RoomPairedInstanceStore(
        coordinatorDb.pairedInstanceDao()
    )

    /** F1: phone-only durable remote chat cache, keyed per desktop (no wire change). */
    private val remoteChatDao: RemoteChatDao = coordinatorDb.remoteChatDao()

    private val api: CoordinatorApi = OkHttpCoordinatorApi(
        authTokenProvider = { instanceId ->
            secretStore.get(PairingSecretKeys.authToken(instanceId.value))
        },
        endpointProvider = { instanceId ->
            pairedInstanceStore.get(instanceId)?.let { it.lastKnownHost to it.lastKnownPort }
        },
    )

    val pairingManager: PairingManager = PairingManagerImpl(pairedInstanceStore, api, secretStore)

    val nodeRegistration: NodeRegistrationCapability =
        DefaultNodeRegistrationCapability(appContext, api, pairedInstanceStore)

    fun observeDiscoveredInstances(): Flow<List<DiscoveredInstance>> =
        discovery.observeDiscoveredInstances()

    fun observeDiscoveryState(): StateFlow<DiscoveryState> = discovery.observeDiscoveryState()

    fun startDiscovery() = discovery.startDiscovery()

    fun stopDiscovery() = discovery.stopDiscovery()

    override fun observePairedInstances(): Flow<List<PairedInstance>> = pairingManager.observePairedInstances()

    /**
     * The durable active desktop (M2): last used wins, never-used rows fall
     * back to most-recently paired. Derived from the same rows as
     * [observePairedInstances], so unpairing the active desktop moves the
     * selection automatically.
     */
    fun observeActiveDesktop(): Flow<PairedInstance?> =
        observePairedInstances().map { resolveActiveDesktop(it) }

    /** Records a successful probe (durable lastSeen, plus the version it reported). */
    suspend fun recordDesktopSeen(instanceId: InstanceId, protocolVersion: String? = null) =
        pairedInstanceStore.markSeen(instanceId, System.currentTimeMillis(), protocolVersion)

    /** Records a successful monitor/chat connection (durable lastConnected). */
    override suspend fun recordDesktopConnected(instanceId: InstanceId, protocolVersion: String?) =
        pairedInstanceStore.markConnected(instanceId, System.currentTimeMillis(), protocolVersion)

    override suspend fun markDesktopRequiresRepair(instanceId: InstanceId) =
        pairingManager.markRequiresRepair(instanceId)

    /** Makes [instanceId] the active desktop by stamping lastUsedAt. */
    suspend fun markDesktopUsed(instanceId: InstanceId) =
        pairedInstanceStore.markUsed(instanceId, System.currentTimeMillis())

    /**
     * Keeps a paired record's host:port in sync with mDNS re-advertisements
     * (DHCP changes). Returns true when the stored endpoint was updated.
     */
    suspend fun refreshPairedEndpoint(instance: DiscoveredInstance): Boolean =
        pairingManager.refreshEndpoint(instance)

    /**
     * Cheap GET /version probe for the Companion screen's connection state.
     * Throws when the desktop is unreachable; the caller maps that to ERROR.
     */
    suspend fun probeInstance(instanceId: InstanceId): ProtocolOffer =
        api.probeVersion(instanceId)

    /**
     * Protocol §2.3 negotiation against one paired desktop. Besides returning
     * the version the desktop will use, this updates the connection state
     * that the chat surface observes (CONNECTED / UNSUPPORTED_VERSION /
     * AUTH_LOST / DISCONNECTED), so "update required" and "re-pair" can
     * actually surface instead of staying invisible.
     */
    suspend fun negotiateProtocolVersion(instanceId: InstanceId): ProtocolVersion =
        api.negotiateProtocolVersion(instanceId, ProtocolVersion.CURRENT)

    /**
     * Manual host:port fallback per protocol §2.1 — always available, not
     * gated behind a "troubleshooting" menu (PRD.md §6.2). Wraps the target
     * as a synthetic [DiscoveredInstance] with an unknown instanceId; the
     * real instanceId is only known once `/version` or `/pairing/begin`
     * responds, so callers should treat this as a pairing *candidate*, not
     * a resolved instance.
     */
    fun manualEndpoint(host: String, port: Int): ManualEndpoint = ManualEndpoint(host, port)

    /**
     * S6a pairing-link/QR path (spec §2.1): redeems a parsed one-time link
     * directly on its `host:port` via `/pairing/confirm`, with no
     * `/pairing/begin`. UI reaches pairing only through this boundary.
     */
    suspend fun acceptPairingLink(link: PairingLink): PairingAttemptResult =
        pairingManager.confirmPairingLink(link)

    // Coordinator status/run monitor (protocol §2.4, PRD.md §6.3). Plain
    // suspend pass-throughs to CoordinatorApi rather than Flows — the
    // monitor ViewModel polls these on an interval (no server push/WS for
    // status/runs in WIRE_CONTRACT.md's v1 draft; only remote chat uses a
    // live socket, and that's still Phase 3). Exposed here, not from
    // `transport` directly, per protocol §3.4.
    override suspend fun getStatus(instanceId: InstanceId): CoordinatorStatusInfo = api.getStatus(instanceId)

    override suspend fun listRuns(instanceId: InstanceId): List<AgentRunSummary> = api.listRuns(instanceId)

    /** Companion long-poll for run-state events (KMA-288). Plain suspend
     * pass-through to CoordinatorApi, like the monitor calls above. */
    override suspend fun pollNotifications(instanceId: InstanceId, since: Long, waitMs: Long): NotificationsPage =
        api.pollNotifications(instanceId, since, waitMs)

    override suspend fun getRunDetail(instanceId: InstanceId, runId: String): AgentRunDetail =
        api.getRunDetail(instanceId, runId)

    suspend fun cancelRun(instanceId: InstanceId, runId: String) =
        api.cancelRun(instanceId, runId)

    suspend fun injectRunMessage(instanceId: InstanceId, runId: String, text: String): String =
        api.injectRunMessage(instanceId, runId, text)

    /** POST /runs/{id}/approve — workflow gate (KMA-288). */
    suspend fun approveRun(instanceId: InstanceId, runId: String, workflowRunId: String) =
        api.approveRun(instanceId, runId, workflowRunId)

    /** POST /runs/{id}/reject — workflow gate ack (KMA-288). */
    suspend fun rejectRun(instanceId: InstanceId, runId: String, workflowRunId: String) =
        api.rejectRun(instanceId, runId, workflowRunId)

    /** POST /runs/{id}/edits/accept (KMA-288). */
    suspend fun acceptRunEdits(
        instanceId: InstanceId,
        runId: String,
        request: ApplyEditsRequest,
    ): ApplyEditsResult = api.acceptRunEdits(instanceId, runId, request)

    /** POST /runs/{id}/edits/reject (KMA-288). */
    suspend fun rejectRunEdits(
        instanceId: InstanceId,
        runId: String,
        request: ApplyEditsRequest,
    ) = api.rejectRunEdits(instanceId, runId, request)

    // Remote chat (protocol §2.4, PRD.md §6.4). The flow opens the chat
    // socket on collect and closes it on cancel; send throws IOException
    // when no stream is open/writable so the UI can keep the draft and show
    // the disconnected state instead of silently dropping the message.
    fun observeRemoteChat(instanceId: InstanceId): Flow<RemoteChatMessage> =
        api.observeRemoteChat(instanceId)

    suspend fun sendRemoteChatMessage(instanceId: InstanceId, text: String) =
        api.sendRemoteChatMessage(instanceId, text)

    // F1: durable, phone-only chat history per desktop. The wire contract has
    // no session_id yet, so [DEFAULT_REMOTE_CHAT_SESSION_ID] is the single
    // stable local partition for one instance_id. Cached rows are marked
    // "cached" by the UI and never presented as freshly delivered.

    fun observeRemoteChatHistory(instanceId: InstanceId): Flow<List<RemoteChatMessage>> =
        remoteChatDao.observeSession(instanceId.value, DEFAULT_REMOTE_CHAT_SESSION_ID)
            .map { rows -> rows.map { it.toRemoteChatMessage() } }

    suspend fun loadRemoteChatHistory(instanceId: InstanceId): List<RemoteChatMessage> =
        remoteChatDao.getSession(instanceId.value, DEFAULT_REMOTE_CHAT_SESSION_ID)
            .map { it.toRemoteChatMessage() }

    /** Best-effort upsert by desktop message id, then caps old rows. */
    suspend fun cacheRemoteChatMessage(instanceId: InstanceId, message: RemoteChatMessage) {
        remoteChatDao.upsert(message.toEntity(instanceId.value))
        remoteChatDao.trimOldest(
            instanceId = instanceId.value,
            sessionId = DEFAULT_REMOTE_CHAT_SESSION_ID,
            keepCount = REMOTE_CHAT_HISTORY_ROW_LIMIT,
        )
    }

    /** Explicit unpair cleanup: drops every cached session for [instanceId]. */
    suspend fun clearRemoteChatHistory(instanceId: InstanceId) =
        remoteChatDao.deleteForInstance(instanceId.value)

    fun observeConnectionState(instanceId: InstanceId): Flow<CoordinatorConnectionState> =
        api.observeConnectionState(instanceId)

    /**
     * Unpair cleanup (M7): drops the transport entries that outlive a paired
     * record (connection state, chat socket) so the desktop can't keep
     * showing a live stream after it was removed.
     */
    suspend fun disconnectDesktop(instanceId: InstanceId) = api.disconnect(instanceId)
}
