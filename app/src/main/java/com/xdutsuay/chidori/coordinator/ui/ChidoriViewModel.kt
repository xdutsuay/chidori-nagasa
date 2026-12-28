package com.xdutsuay.chidori.coordinator.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.xdutsuay.chidori.App
import com.xdutsuay.chidori.R
import com.xdutsuay.chidori.coordinator.discovery.DiscoveryState
import com.xdutsuay.chidori.coordinator.model.AgentRunDetail
import com.xdutsuay.chidori.coordinator.model.AgentRunSummary
import com.xdutsuay.chidori.coordinator.model.ApplyEditsRequest
import com.xdutsuay.chidori.coordinator.model.CoordinatorConnectionState
import com.xdutsuay.chidori.coordinator.model.CoordinatorStatus
import com.xdutsuay.chidori.coordinator.model.DiscoveredInstance
import com.xdutsuay.chidori.coordinator.model.InstanceId
import com.xdutsuay.chidori.coordinator.model.PairedInstance
import com.xdutsuay.chidori.coordinator.model.PairingState
import com.xdutsuay.chidori.coordinator.model.ProtocolVersion
import com.xdutsuay.chidori.coordinator.model.resolveActiveDesktop
import com.xdutsuay.chidori.coordinator.notifications.CompanionWidgetUpdater
import com.xdutsuay.chidori.coordinator.notifications.NeedsYouBadgeStore
import com.xdutsuay.chidori.coordinator.notifications.NeedsYouNotification
import com.xdutsuay.chidori.coordinator.notifications.NeedsYouPendingHold
import com.xdutsuay.chidori.coordinator.node.NodeInferenceHub
import com.xdutsuay.chidori.coordinator.pairing.PairingAttemptResult
import com.xdutsuay.chidori.coordinator.pairing.PairingLink
import com.xdutsuay.chidori.coordinator.pairing.PairingLinkFailure
import com.xdutsuay.chidori.coordinator.pairing.PairingLinkPendingHold
import com.xdutsuay.chidori.coordinator.pairing.PairingLinkResult
import com.xdutsuay.chidori.coordinator.transport.isAuthLost
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.cancellation.CancellationException

/**
 * Backs the Settings -> Chidori Desktop screen (PRD.md §6.2/§6.3/§6.4,
 * v1 client-mode only — no run-triggering or node mode; see ROADMAP.md).
 *
 * Talks only to [App.coordinatorRepository] (CHIDORI_PROTOCOL.md §3.4 —
 * this is the ViewModel layer, so it's the appropriate place to hold that
 * single reference; it must not reach into `discovery`/`pairing`/
 * `transport` types directly).
 */
class ChidoriViewModel(
    app: Application,
    private val savedStateHandle: SavedStateHandle,
) : AndroidViewModel(app) {

    private val coordinatorRepository = (app as App).coordinatorRepository
    private val companionSessions = (app as App).companionSessions
    private val companionDriver = (app as App).companionDriver

    private val _discoveredInstances = MutableStateFlow<List<DiscoveredInstance>>(emptyList())
    val discoveredInstances: StateFlow<List<DiscoveredInstance>> = _discoveredInstances.asStateFlow()

    private val _pairedInstances = MutableStateFlow<List<PairedInstance>>(emptyList())
    val pairedInstances: StateFlow<List<PairedInstance>> = _pairedInstances.asStateFlow()

    private val _manualHost = MutableStateFlow("")
    val manualHost: StateFlow<String> = _manualHost.asStateFlow()

    private val _manualPort = MutableStateFlow(ProtocolVersion.DEFAULT_COMPANION_PORT.toString())
    val manualPort: StateFlow<String> = _manualPort.asStateFlow()

    /** S6a paste field state; shared by phone hub and tablet detail pane. */
    private val _pairingLinkInput = MutableStateFlow("")
    val pairingLinkInput: StateFlow<String> = _pairingLinkInput.asStateFlow()

    /** Inline parse / version-mismatch error beneath the paste field and inside the QR scanner. */
    private val _pairingLinkError = MutableStateFlow<String?>(null)
    val pairingLinkError: StateFlow<String?> = _pairingLinkError.asStateFlow()

    /** S6b: QR scanner sheet is open only after an explicit "Scan QR code" tap. */
    private val _qrScannerVisible = MutableStateFlow(false)
    val qrScannerVisible: StateFlow<Boolean> = _qrScannerVisible.asStateFlow()

    /** Link targeting an already-paired desktop; requires explicit replacement. */
    private val _pendingReplaceLink = MutableStateFlow<PairingLink?>(null)
    val pendingReplaceLinkName: StateFlow<String?> = _pendingReplaceLink
        .map { it?.displayName }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _pairingInProgressFor = MutableStateFlow<InstanceId?>(null)
    val pairingInProgressFor: StateFlow<InstanceId?> = _pairingInProgressFor.asStateFlow()

    /**
     * Staged pairing sheet (S2): CONTACTING -> ENTER_CODE -> VERIFYING ->
     * CONNECTED, with the optional `pairing_code_hint` and inline code errors.
     * The sheet opens as soon as the user taps Pair and only advances to
     * ENTER_CODE after /pairing/begin succeeds.
     */
    private val _pairingSheet = MutableStateFlow<PairingSheetState>(PairingSheetState.Hidden)
    val pairingSheet: StateFlow<PairingSheetState> = _pairingSheet.asStateFlow()

    /** Keeps the CONNECTED beat visible briefly before dismissing the sheet. */
    private var connectedSheetJob: Job? = null

    private val _lastPairingError = MutableStateFlow<String?>(null)
    val lastPairingError: StateFlow<String?> = _lastPairingError.asStateFlow()

    private val _pairingSuccessMessage = MutableStateFlow<String?>(null)
    val pairingSuccessMessage: StateFlow<String?> = _pairingSuccessMessage.asStateFlow()

    private val _unpairConfirmFor = MutableStateFlow<InstanceId?>(null)
    val unpairConfirmFor: StateFlow<InstanceId?> = _unpairConfirmFor.asStateFlow()

    // --- Companion link state ---------------------------------------------
    // Per-instance reachability, probed with GET /version while the Companion
    // screen is visible (and mirrored from the monitor poll while it is open).
    // UI-level only; nothing here is sent to the desktop.
    val linkStates: StateFlow<Map<String, CompanionLinkInfo>> = companionSessions.linkStates

    private val _discoveryState = MutableStateFlow(DiscoveryState.IDLE)
    val discoveryState: StateFlow<DiscoveryState> = _discoveryState.asStateFlow()

    /**
     * Durable active desktop (M2): the desktop the user last monitored or
     * chatted with, or the most recently paired one when nothing has been used
     * yet. Restored from Room on launch (it used to live only in
     * [SavedStateHandle], so a fresh start lost it) and governs new chat /
     * node offering / the hub's "Ask desktop" entry point.
     */
    val activeDesktop: StateFlow<PairedInstance?> = coordinatorRepository.observeActiveDesktop()
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /**
     * Desktop detail surface (M3): non-null while one paired desktop is open.
     * Kept in the ViewModel so the phone Fragment and the tablet detail pane
     * share the same selection/back behavior; it re-resolves against Room so
     * metadata (last seen, pairing state) never goes stale on screen.
     */
    private val _desktopDetail = MutableStateFlow<PairedInstance?>(null)
    val desktopDetail: StateFlow<PairedInstance?> = _desktopDetail.asStateFlow()

    private var linksVisible = true

    /**
     * Foreground-only reconnect (plan §7 decision 7): polling loops run only
     * while this screen is resumed. Returning to the foreground resyncs
     * immediately instead of waiting for the next interval.
     */
    private var foreground = true
    private var probeJob: Job? = null

    /** M1: per-desktop priority, backoff, concurrency cap and no-starvation. */
    private val probeScheduler = CompanionProbeScheduler()

    /** Wakes the probe loop early (retry now / foreground resync). */
    private val probeWake = Channel<Unit>(Channel.CONFLATED)

    /** Endpoints already reconciled this screen session ("id@host:port"). */
    private val refreshedEndpoints = mutableSetOf<String>()

    // --- Coordinator monitor (PRD.md §6.3) ---------------------------------
    // Multi-session (M6): CompanionSessions (process-wide, on App) owns one
    // MonitorSession per open desktop, each with its own status, runs,
    // failure counter, backoff, needs-you cursor and stale/auth-lost flags.
    // The flows below only mirror the visible session into the UI; a failure
    // in one session can never flip another's state.
    //
    // Held in the ViewModel rather than a second one so the same instance
    // backs both the phone (ChidoriFragment) and tablet (ChidoriDetailContent)
    // paths, and so the monitor renders in place inside the Chidori screen
    // without a second nav destination. Read-only per protocol §2.4's v1
    // scope.

    private val visibleMonitor: StateFlow<MonitorSession?> = combine(
        companionSessions.sessions,
        companionSessions.visibleSessionId,
    ) { sessions, visibleId -> sessions.firstOrNull { it.instanceId == visibleId } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val monitoredInstance: StateFlow<PairedInstance?> = visibleMonitor
        .map { it?.instance }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun <T> monitorFlow(
        read: (MonitorSession) -> StateFlow<T>,
        initial: T,
    ): StateFlow<T> = visibleMonitor
        .flatMapLatest { session -> session?.let(read) ?: flowOf(initial) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, initial)

    val monitorStatus: StateFlow<CoordinatorStatus?> = monitorFlow({ it.status }, null)
    val monitorStatusMessage: StateFlow<String?> = monitorFlow({ it.statusMessage }, null)
    val monitorRuns: StateFlow<List<AgentRunSummary>> = monitorFlow({ it.runs }, emptyList())
    val monitorRunDetail: StateFlow<AgentRunDetail?> = monitorFlow({ it.runDetail }, null)
    val monitorRunningSteps: StateFlow<Map<String, String>> = monitorFlow({ it.runningSteps }, emptyMap())
    val monitorLastUpdatedEpochMillis: StateFlow<Long?> = monitorFlow({ it.lastUpdated }, null)
    val monitorStale: StateFlow<Boolean> = monitorFlow({ it.stale }, false)
    val monitorAuthLost: StateFlow<Boolean> = monitorFlow({ it.authLost }, false)

    /** Chips for the monitor's session row (visible chip highlighted). */
    val monitorTabs: StateFlow<List<MonitorSessionTab>> = combine(
        companionSessions.sessions,
        companionSessions.visibleSessionId,
    ) { _, _ -> companionSessions.tabs() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _runInjectInput = MutableStateFlow("")
    val runInjectInput: StateFlow<String> = _runInjectInput.asStateFlow()

    private val _runControlInProgress = MutableStateFlow(false)
    val runControlInProgress: StateFlow<Boolean> = _runControlInProgress.asStateFlow()

    /** Result of the last accept-edits call (P0-3), shown in the monitor until dismissed. */
    private val _runEditsResult = MutableStateFlow<EditsResultSummary?>(null)
    val runEditsResult: StateFlow<EditsResultSummary?> = _runEditsResult.asStateFlow()

    init {
        viewModelScope.launch {
            coordinatorRepository.observeDiscoveryState()
                .collect { _discoveryState.value = it }
        }
        viewModelScope.launch {
            coordinatorRepository.observeDiscoveredInstances()
                .collect {
                    _discoveredInstances.value = it
                    refreshPairedEndpoints(it)
                }
        }
        viewModelScope.launch {
            coordinatorRepository.observePairedInstances()
                .collect { list ->
                    _pairedInstances.value = list
                    CompanionWidgetUpdater.setDesktopNames(
                        list.associate { it.instanceId.value to it.displayName },
                    )
                    refreshPairedEndpoints(_discoveredInstances.value)
                    syncDesktopDetail(list)
                    syncChatSessions(list)
                    companionSessions.sync(list)
                    restoreMonitoredInstanceIfNeeded(list)
                    tryOpenPendingNeedsYou(list)
                    maybeOpenPendingRemoteChat(list)
                }
        }
        coordinatorRepository.startDiscovery()
        startLinkProbeLoop()
    }

    /** Leases acquired by *this* ViewModel (scoped release on onCleared). */
    private val heldMonitorLeases = mutableSetOf<String>()

    override fun onCleared() {
        super.onCleared()
        coordinatorRepository.stopDiscovery()
        // The surface is gone for good (not a rotation): drop only this
        // ViewModel's leases. Process-wide sessions, their cursors, backoff and
        // the driver's polling stay alive for any other surface holding them,
        // and for a later re-open.
        heldMonitorLeases.toList().forEach { companionSessions.release(it) }
        heldMonitorLeases.clear()
    }

    fun onManualHostChanged(value: String) {
        _manualHost.value = value
    }

    fun onManualPortChanged(value: String) {
        // Keep it digits-only; a malformed port is a UI-layer concern, not
        // something to let reach CoordinatorApi.
        _manualPort.value = value.filter { it.isDigit() }
    }

    /** Pairing from the Nearby list (plan §7 decision 5: auto-opens the monitor). */
    fun beginPairing(instance: DiscoveredInstance) {
        startPairing(instance, PairingOrigin.NEARBY)
    }

    private fun startPairing(instance: DiscoveredInstance, origin: PairingOrigin) {
        connectedSheetJob?.cancel()
        val target = PairingTarget(
            instanceId = instance.instanceId,
            displayName = instance.displayName,
            host = instance.host,
            port = instance.port,
            origin = origin,
        )
        _pairingInProgressFor.value = instance.instanceId
        _lastPairingError.value = null
        _pairingSheet.value = _pairingSheet.value.start(target)
        viewModelScope.launch {
            val result = coordinatorRepository.pairingManager.beginPairing(instance)
            val active = (_pairingSheet.value as? PairingSheetState.Active)
                ?.takeIf { it.target == target } ?: return@launch
            if (result.state == PairingState.PAIRING_IN_PROGRESS) {
                // Begin succeeded: the desktop is now showing a code.
                _pairingSheet.value = active.beginSucceeded(result.pairingCodeHint)
            } else {
                _lastPairingError.value =
                    pairingFailureText(instance.displayName, result.errorDetail)
                _pairingInProgressFor.value = null
                _pairingSheet.value = PairingSheetState.Hidden
            }
        }
    }

    /**
     * Manual host:port fallback (protocol §2.1 — required in v1, not
     * gated behind mDNS working). The real instance_id isn't knowable
     * before first contact, so pairing starts under a deterministic
     * placeholder; PairingManager re-keys the record to the server-asserted
     * id from `/pairing/confirm`. [PairingOrigin.MANUAL] keeps the hub and
     * shows the pairing success banner instead of auto-opening the monitor.
     */
    fun beginManualPairing() {
        val host = _manualHost.value.trim()
        val port = _manualPort.value.toIntOrNull()
        if (host.isEmpty() || port == null || port !in 1..65535) return
        val placeholder = DiscoveredInstance(
            instanceId = InstanceId("manual:$host:$port"),
            displayName = "$host:$port",
            host = host,
            port = port,
            protocolVersion = ProtocolVersion.CURRENT,
            pairingRequired = true,
        )
        startPairing(placeholder, PairingOrigin.MANUAL)
    }

    fun onPairingLinkInputChanged(value: String) {
        _pairingLinkInput.value = value
        _pairingLinkError.value = null
    }

    /**
     * Single entry point for S6a paste, `chidori://pair` deep links and (later)
     * S6b QR scan. Strict parse happens first — an invalid or secret-bearing
     * link never reaches the network. Valid links confirm directly via
     * [CoordinatorRepository.acceptPairingLink] with no `/pairing/begin`.
     */
    fun acceptPairingLink(raw: String) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return
        // Clear the field on every attempt so a secret-bearing link doesn't
        // linger in Compose state (spec §2.3 step 5 / §3).
        _pairingLinkInput.value = ""
        _pairingLinkError.value = null
        when (val parsed = PairingLink.parse(trimmed)) {
            is PairingLinkResult.Invalid -> {
                _pairingLinkError.value = parsed.message { getApplication<Application>().getString(it) }
            }
            is PairingLinkResult.Valid -> {
                val link = parsed.link
                if (link.isUnsupportedVersionHint()) {
                    _pairingLinkError.value = getApplication<Application>().getString(
                        R.string.pairing_link_error_version_mismatch,
                        link.protocolVersion?.value.orEmpty(),
                        ProtocolVersion.CURRENT.value,
                    )
                    return
                }
                val existing = _pairedInstances.value.firstOrNull { it.instanceId == link.instanceId }
                if (existing != null && existing.pairingState == PairingState.PAIRED) {
                    // Spec §2.2(7): never silently replace an existing token.
                    _pendingReplaceLink.value = link
                    return
                }
                submitPairingLink(link)
            }
        }
    }

    /** Opens the scanner only on tap; clears any stale paste error first. */
    fun openQrScanner() {
        _pairingLinkError.value = null
        _qrScannerVisible.value = true
    }

    fun closeQrScanner() {
        _qrScannerVisible.value = false
    }

    /**
     * S6b camera decode result: shares the exact paste/deep-link path
     * ([acceptPairingLink]) — no separate confirm path. A rejected link keeps the
     * scanner up so its inline error (e.g. expired, secret-bearing) and the
     * "Paste link instead" fallback stay visible; valid links close the camera.
     */
    fun acceptScannedPairingPayload(raw: String) {
        acceptPairingLink(raw)
        // A valid link (including one awaiting replace confirmation) closes the
        // camera; a parse/version rejection leaves the scanner up with its error.
        if (_pairingLinkError.value == null) {
            _qrScannerVisible.value = false
        }
    }

    /** Consumes the process-wide pending `chidori://pair` link from MainActivity. */
    fun consumePairingLinkPending() {
        val raw = PairingLinkPendingHold.take() ?: return
        acceptPairingLink(raw)
    }

    fun confirmReplacePairingLink() {
        val link = _pendingReplaceLink.value ?: return
        _pendingReplaceLink.value = null
        submitPairingLink(link)
    }

    fun dismissReplacePairingLink() {
        _pendingReplaceLink.value = null
    }

    private fun submitPairingLink(link: PairingLink) {
        connectedSheetJob?.cancel()
        _pairingLinkError.value = null
        _lastPairingError.value = null
        _pairingInProgressFor.value = link.instanceId
        _pairingSheet.value = PairingSheetState.Hidden.startLink(link)
        viewModelScope.launch {
            val result = coordinatorRepository.acceptPairingLink(link)
            val active = (_pairingSheet.value as? PairingSheetState.Active)
                ?.takeIf { it.target.instanceId == link.instanceId && it.stage == PairingStage.CONFIRMING_LINK }
                ?: return@launch
            if (result.state == PairingState.PAIRED) {
                _pairingSheet.value = active.linkConfirmSucceeded(result.protocolVersion)
                _pairingInProgressFor.value = null
                _desktopDetail.value = null
                // Decision §7.5: LINK never auto-opens the monitor; show the hub banner.
                _pairingSuccessMessage.value = getApplication<Application>().getString(
                    R.string.chidori_pairing_success_banner,
                    active.target.displayName,
                )
                connectedSheetJob?.cancel()
                connectedSheetJob = viewModelScope.launch {
                    delay(CONNECTED_STAGE_VISIBLE_MILLIS)
                    if ((_pairingSheet.value as? PairingSheetState.Active)?.stage == PairingStage.CONNECTED) {
                        _pairingSheet.value = PairingSheetState.Hidden
                    }
                }
            } else {
                _pairingInProgressFor.value = null
                _pairingSheet.value = active.linkConfirmFailed(linkFailureText(link, result))
            }
        }
    }

    private fun linkFailureText(link: PairingLink, result: PairingAttemptResult): String {
        val app = getApplication<Application>()
        return when (result.linkFailure) {
            PairingLinkFailure.EXPIRED_OR_USED ->
                app.getString(R.string.pairing_link_failed_expired_or_used)
            PairingLinkFailure.UNREACHABLE ->
                app.getString(R.string.pairing_link_failed_unreachable, link.address)
            PairingLinkFailure.OTHER -> when {
                result.errorDetail?.contains("auth_token", ignoreCase = true) == true ->
                    app.getString(R.string.pairing_link_failed_no_token)
                else -> app.getString(R.string.pairing_link_failed_generic)
            }
            null -> app.getString(R.string.pairing_link_failed_generic)
        }
    }

    fun confirmPairingCode(instanceId: InstanceId, code: String) {
        val active = _pairingSheet.value as? PairingSheetState.Active ?: return
        if (active.target.instanceId != instanceId || active.stage != PairingStage.ENTER_CODE) return
        if (code.isBlank()) return
        _pairingSheet.value = active.confirmStarted()
        viewModelScope.launch {
            val result = coordinatorRepository.pairingManager.confirmPairingCode(instanceId, code)
            val current = (_pairingSheet.value as? PairingSheetState.Active)
                ?.takeIf { it.target.instanceId == instanceId } ?: return@launch
            if (result.state == PairingState.PAIRED) {
                val target = current.target
                _pairingSheet.value = current.confirmSucceeded(result.protocolVersion)
                _pairingInProgressFor.value = null
                // Re-pairing from the detail returns to the hub, where the
                // success message and the refreshed row are visible.
                _desktopDetail.value = null
                val paired = _pairedInstances.value.firstOrNull { it.instanceId == instanceId }
                    ?: PairedInstance(
                        instanceId = instanceId,
                        displayName = target.displayName,
                        lastKnownHost = target.host,
                        lastKnownPort = target.port,
                        pairingState = PairingState.PAIRED,
                    )
                // Decision #5: only Nearby pairing auto-opens the monitor;
                // manual entry keeps the existing success banner on the hub.
                if (shouldAutoOpenMonitor(target.origin)) {
                    openMonitor(paired)
                } else if (shouldShowPairingSuccessBanner(target.origin)) {
                    _pairingSuccessMessage.value = getApplication<Application>().getString(
                        R.string.chidori_pairing_success_banner,
                        target.displayName,
                    )
                }
                connectedSheetJob?.cancel()
                connectedSheetJob = viewModelScope.launch {
                    delay(CONNECTED_STAGE_VISIBLE_MILLIS)
                    if ((_pairingSheet.value as? PairingSheetState.Active)?.stage == PairingStage.CONNECTED) {
                        _pairingSheet.value = PairingSheetState.Hidden
                    }
                }
            } else {
                // Keep the sheet on ENTER_CODE with an inline reason: a
                // wrong/expired code can be retried without re-running
                // /pairing/begin on the desktop.
                _pairingSheet.value = current.confirmFailed(pairingCodeFailureText(result.errorDetail))
            }
        }
    }

    /** Back/outside dismissal of the sheet; leaves any unfinished record recoverable. */
    fun dismissPairingSheet() {
        val active = _pairingSheet.value as? PairingSheetState.Active ?: return
        // Never abandon an in-flight handshake; CONNECTED/FAILED may be dismissed early.
        if (active.stage == PairingStage.CONTACTING ||
            active.stage == PairingStage.VERIFYING ||
            active.stage == PairingStage.CONFIRMING_LINK
        ) return
        connectedSheetJob?.cancel()
        _pairingSheet.value = PairingSheetState.Hidden
        if (active.stage != PairingStage.CONNECTED) _pairingInProgressFor.value = null
    }

    /**
     * Cleanly cancels an unfinished pairing: closes the sheet and removes the
     * PAIRING_IN_PROGRESS record locally (with a best-effort DELETE via the
     * existing /pairing/{id} endpoint, no new wire contract).
     */
    fun cancelPairing(instanceId: InstanceId) {
        connectedSheetJob?.cancel()
        if ((_pairingSheet.value as? PairingSheetState.Active)?.target?.instanceId == instanceId) {
            _pairingSheet.value = PairingSheetState.Hidden
        }
        if (_pairingInProgressFor.value == instanceId) _pairingInProgressFor.value = null
        unpair(instanceId)
    }

    /**
     * Recovers an orphaned PAIRING_IN_PROGRESS row (or re-pairs an existing
     * desktop): re-runs /pairing/begin against the stored endpoint so the
     * desktop mints a fresh code and the staged sheet can drive it to CONNECTED.
     */
    fun resumePairing(instance: PairedInstance) {
        startPairing(
            DiscoveredInstance(
                instanceId = instance.instanceId,
                displayName = instance.displayName,
                host = instance.lastKnownHost,
                port = instance.lastKnownPort,
                protocolVersion = ProtocolVersion.CURRENT,
                pairingRequired = true,
            ),
            PairingOrigin.EXISTING,
        )
    }

    fun dismissPairingSuccess() {
        _pairingSuccessMessage.value = null
    }

    fun requestUnpair(instanceId: InstanceId) {
        _unpairConfirmFor.value = instanceId
    }

    fun dismissUnpairConfirm() {
        _unpairConfirmFor.value = null
    }

    fun confirmUnpair() {
        val instanceId = _unpairConfirmFor.value ?: return
        _unpairConfirmFor.value = null
        unpair(instanceId)
    }

    /**
     * Unpairs one desktop and drops every runtime trace of it (M7): its
     * monitor session, chat session/socket, link chip, node registration,
     * badge entry, held deep link and the transport's connection/chat
     * entries. Other desktops are untouched.
     */
    fun unpair(instanceId: InstanceId) {
        val id = instanceId.value
        closeMonitorSession(instanceId)
        if (_desktopDetail.value?.instanceId == instanceId) _desktopDetail.value = null
        companionSessions.removeLink(id)
        val chat = chatSessions.remove(id)
        if (chat != null) {
            if (chat === activeChat) setActiveChat(null)
            chat.stopStreams()
        }
        clearNodeOffering(instanceId)
        NeedsYouBadgeStore.remove(id)
        CompanionWidgetUpdater.refresh(getApplication())
        NeedsYouPendingHold.discardFor(id)
        // Posted alerts for this desktop would otherwise outlive the pairing
        // (their deep link now leads nowhere).
        NeedsYouNotification.cancelForDesktop(getApplication(), id)
        probeScheduler.retryNow(id)
        viewModelScope.launch {
            // Transport entries outlive the paired row otherwise: a stale
            // AUTH_LOST chip or a live chat socket for a desktop that is gone.
            coordinatorRepository.disconnectDesktop(instanceId)
            // F1: cached chat history is scoped to the pairing; best-effort
            // cleanup so a DB error can never block unpair.
            runCatching { coordinatorRepository.clearRemoteChatHistory(instanceId) }
            coordinatorRepository.pairingManager.unpair(instanceId)
        }
    }

    fun dismissError() {
        _lastPairingError.value = null
    }

    // --- Companion link probing -------------------------------------------

    /** Called by the screen's Compose content: probes pause when it leaves. */
    fun setCompanionLinksVisible(visible: Boolean) {
        linksVisible = visible
        if (visible) startLinkProbeLoop() else stopLinkProbeLoop()
    }

    private fun startLinkProbeLoop() {
        if (!foreground || !linksVisible || probeJob?.isActive == true) return
        while (probeWake.tryReceive().isSuccess) {
            // drop stale wake-ups from a previous loop
        }
        probeJob = viewModelScope.launch {
            while (isActive && foreground && linksVisible) {
                scheduleDueProbes(this)
                awaitProbeTick()
            }
        }
    }

    private fun stopLinkProbeLoop() {
        probeJob?.cancel()
        probeJob = null
    }

    private suspend fun awaitProbeTick() {
        withTimeoutOrNull(PROBE_TICK_MILLIS) { probeWake.receive() }
    }

    // --- Foreground lifecycle (plan §7 decision 7) -------------------------

    /**
     * Resume hook (Fragment onResume / Compose ON_RESUME): restart every
     * foreground-only loop and resync right away, so a network that came
     * back while the app was away doesn't wait out a backoff delay.
     */
    fun onForeground() {
        if (foreground) return
        foreground = true
        // Foreground resync: every backoff is forgotten, so desktops that
        // failed while we were away are retried immediately (plan §7 decision 7).
        probeScheduler.onForeground()
        probeWake.trySend(Unit)
        coordinatorRepository.startDiscovery()
        if (linksVisible) startLinkProbeLoop()
        // The process-wide driver resumes held sessions on App's foreground
        // transition (resetting their failure budget and waking their loops);
        // wake once more for surfaces resumed inside this ViewModel.
        companionDriver.wakeAll()
        // Chat is its own per-desktop surface (M4): resync the visible session
        // even when no monitor is open.
        activeChat?.let { session ->
            session.backoff.reset()
            updateChat(session) { it.copy(reconnectAttempt = 0) }
            startChatStreams(session)
        }
    }

    /** Pause hook: stop polling/streaming; state stays for an instant resync on return. */
    fun onBackground() {
        if (!foreground) return
        foreground = false
        probeScheduler.onBackground()
        stopLinkProbeLoop()
        coordinatorRepository.stopDiscovery()
        // Monitor/needs-you loops are driven process-wide and gated by
        // App.isAppInForeground / surface leases, so a screen pause (e.g.
        // rotation) does not stop or restart them. Their state stays for an
        // instant resync on return.
        // Keep the conversation, draft and backoff; only the socket stops.
        activeChat?.let { session ->
            session.stopStreams()
            _chatUi.value = session.state.value
        }
    }

    /**
     * M1: pick the next due probes with the scheduler (active first, per-desktop
     * backoff, concurrency cap) and launch them. Each probe updates its own
     * link chip and hands the outcome back to the scheduler, so one failing or
     * slow desktop can't delay or starve the others.
     */
    private fun scheduleDueProbes(scope: CoroutineScope) {
        // Only trusted records can answer an authenticated session; a
        // NOT_PAIRED leftover must not show "Connected" just because
        // /version is reachable.
        val probeable = _pairedInstances.value.filter { it.probeable() }
        val known = probeable.mapTo(mutableSetOf()) { it.instanceId.value }
        companionSessions.pruneLinks(known)
        if (probeable.isEmpty()) return
        // Monitor sessions poll their own desktop; don't double-probe them.
        val monitored = companionSessions.sessions.value.mapTo(mutableSetOf()) { it.instanceId }
        val pairing = _pairingInProgressFor.value
        val candidates = probeable
            // The monitor already polls its instance; pairing owns its row.
            .filter { it.instanceId.value !in monitored && it.instanceId != pairing }
            .map { it.toProbeCandidate() }
        probeScheduler
            .select(System.currentTimeMillis(), candidates)
            .forEach { launchProbe(scope, it) }
    }

    private fun PairedInstance.toProbeCandidate(): ProbeCandidate {
        val link = companionSessions.linkStates.value[instanceId.value]
        return ProbeCandidate(
            instanceId = instanceId.value,
            active = activeDesktop.value?.instanceId == instanceId,
            needsYouCount = NeedsYouBadgeStore.countFor(instanceId.value),
            lastCheckedAtEpochMillis = link?.lastCheckedAtEpochMillis,
            lastUsedAtEpochMillis = lastUsedAtEpochMillis,
            consecutiveFailures = link?.consecutiveFailures ?: 0,
            state = link?.state ?: CompanionLinkState.DISCONNECTED,
        )
    }

    private fun launchProbe(scope: CoroutineScope, candidate: ProbeCandidate) {
        if (probeScheduler.isInFlight(candidate.instanceId)) return
        val instance = _pairedInstances.value
            .firstOrNull { it.instanceId.value == candidate.instanceId } ?: return
        probeScheduler.onProbeStarted(candidate.instanceId)
        scope.launch {
            try {
                probeLink(instance, candidate)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // probeLink already folds failures into the link state; one
                // bad probe must never take the scheduler loop down.
            } finally {
                probeScheduler.onProbeCancelled(candidate.instanceId)
            }
        }
    }

    private fun PairedInstance.probeable(): Boolean =
        pairingState == PairingState.PAIRED || pairingState == PairingState.REQUIRES_REPAIR

    private suspend fun probeLink(instance: PairedInstance, candidate: ProbeCandidate) {
        val id = instance.instanceId.value
        val previous = companionSessions.linkStates.value[id]
        val result = runCatching { coordinatorRepository.probeInstance(instance.instanceId) }
        val now = System.currentTimeMillis()
        val next = result.fold(
            onSuccess = { offer ->
                // The desktop answered: durable lastSeen (and the version it
                // reported) even when that version turns out to be unsupported.
                runCatching {
                    coordinatorRepository.recordDesktopSeen(instance.instanceId, offer.recommended.value)
                }
                val mismatch = protocolUpdateDetail(offer)
                if (mismatch != null) {
                    linkWithVersionMismatch(previous, mismatch, now)
                } else {
                    linkAfterProbeSuccess(now)
                }
            },
            onFailure = { failure ->
                linkAfterProbeFailure(
                    previous,
                    describePollThrowable(failure),
                    now,
                    authLost = failure.isAuthLost(),
                )
            },
        )
        companionSessions.setLink(id, next)
        probeScheduler.onProbeResult(now, candidate, next)
        if (next.state == CompanionLinkState.AUTH_LOST) {
            markAuthLost(instance.instanceId, next.detail)
        }
    }

    /** "Reconnect" on a paired row: forget failures and probe right away. */
    fun reconnectLink(instance: PairedInstance) {
        if (!instance.probeable()) return
        val id = instance.instanceId.value
        companionSessions.removeLink(id)
        probeScheduler.retryNow(id)
        probeWake.trySend(Unit)
        if (probeJob?.isActive != true) {
            launchProbe(viewModelScope, instance.toProbeCandidate())
        }
    }

    /**
     * "Re-pair" for a record the desktop no longer trusts (instance_id
     * changed / token revoked): re-runs the code handshake against the
     * stored endpoint, so the user doesn't have to unpair first.
     */
    fun repairPairing(instance: PairedInstance) {
        resumePairing(instance)
    }

    /**
     * Stamps lastUsedAt (the durable active-desktop selection) whenever the
     * user monitors or chats with a desktop; Room's emission then updates
     * [activeDesktop] for every surface. Best-effort: a failed metadata write
     * must not break the session the user just opened.
     */
    private fun markDesktopUsed(instanceId: InstanceId) {
        viewModelScope.launch {
            runCatching { coordinatorRepository.markDesktopUsed(instanceId) }
        }
    }

    // --- Desktop detail (M3) ----------------------------------------------

    /** Opens one paired desktop's detail; the row body is the only entry. */
    fun openDesktopDetail(instance: PairedInstance) {
        _desktopDetail.value =
            _pairedInstances.value.firstOrNull { it.instanceId == instance.instanceId } ?: instance
    }

    fun closeDesktopDetail() {
        _desktopDetail.value = null
    }

    /** Keeps the open detail on the current Room row; closes it if unpaired. */
    private fun syncDesktopDetail(paired: List<PairedInstance>) {
        _desktopDetail.value = _desktopDetail.value?.let { open ->
            paired.firstOrNull { it.instanceId == open.instanceId }
        }
    }

    /** Row radio / detail "Use for chat": stamp the durable active selection. */
    fun setActiveDesktop(instance: PairedInstance) {
        markDesktopUsed(instance.instanceId)
    }

    /**
     * Detail "Chat": opens that desktop's own chat session (M4), independent
     * of whichever monitor happens to be open.
     */
    fun openChatForDesktop(instance: PairedInstance) {
        openChatFor(instance)
    }

    private fun updateMonitoredLink(instanceId: InstanceId, transform: (CompanionLinkInfo?) -> CompanionLinkInfo) {
        companionSessions.updateLink(instanceId.value, transform)
    }

    /**
     * One place for "the desktop no longer trusts this token": mark the link
     * AUTH_LOST, park the monitor/chat surfaces in a re-pair state (never an
     * endless reconnect), and flag the stored record so the row keeps saying
     * Re-pair after a restart. Token storage is untouched.
     */
    private fun markAuthLost(instanceId: InstanceId, detail: String? = null) {
        // Process-wide link/session/record update: survives ViewModel recreation.
        viewModelScope.launch { companionDriver.markAuthLost(instanceId, detail) }
        activeChat?.takeIf { it.instanceId == instanceId.value }?.let { session ->
            updateChat(session) {
                it.copy(
                    authLost = true,
                    connectionState = CoordinatorConnectionState.AUTH_LOST,
                )
            }
        }
    }

    /**
     * mDNS re-advertises a paired desktop at its current address; keep the
     * stored endpoint fresh (DHCP moves desktops) so reconnect doesn't keep
     * dialing an old IP. Re-probes immediately once the record changes.
     */
    private fun refreshPairedEndpoints(discovered: List<DiscoveredInstance>) {
        val pairedIds = _pairedInstances.value.mapTo(mutableSetOf()) { it.instanceId.value }
        discovered.filter { it.instanceId.value in pairedIds }.forEach { instance ->
            val key = "${instance.instanceId.value}@${instance.host}:${instance.port}"
            if (!refreshedEndpoints.add(key)) return@forEach
            viewModelScope.launch {
                if (coordinatorRepository.refreshPairedEndpoint(instance)) {
                    _pairedInstances.value
                        .firstOrNull { it.instanceId == instance.instanceId }
                        ?.let { reconnectLink(it) }
                }
            }
        }
    }

    // --- Node mode (protocol §2.5) ----------------------------------------
    /**
     * Per-desktop node-offering map (M7): true while this phone offers its
     * model to that desktop. The node host still serves one registration at a
     * time (plan §9), so enabling another desktop replaces the offering one
     * instead of pretending two are active.
     */
    private val _nodeOffering = MutableStateFlow<Map<InstanceId, Boolean>>(emptyMap())
    val nodeOffering: StateFlow<Map<InstanceId, Boolean>> = _nodeOffering.asStateFlow()

    /** The single desktop currently offering, for chip/switch labels. */
    val nodeOfferingFor: StateFlow<InstanceId?> = _nodeOffering
        .map { offeringDesktop(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _nodeOfferError = MutableStateFlow<String?>(null)
    val nodeOfferError: StateFlow<String?> = _nodeOfferError.asStateFlow()

    /**
     * Kill switch ([NodeRegistrationCapability.isSupported]) AND an on-device
     * model must be loaded before the offer toggle is shown (KMA-97).
     */
    val nodeOfferSupported: StateFlow<Boolean> = NodeInferenceHub.hasLoadedModel
        .map { hasModel -> coordinatorRepository.nodeRegistration.isSupported && hasModel }
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            initialValue = coordinatorRepository.nodeRegistration.isSupported &&
                NodeInferenceHub.hasLoadedModel.value,
        )

    /** Monitor toggle: offers to the desktop whose monitor session is visible. */
    fun setNodeOffering(enabled: Boolean) {
        val instanceId = companionSessions.visibleSession()?.instance?.instanceId ?: return
        setNodeOfferingFor(instanceId, enabled)
    }

    /**
     * Toggles one desktop's offer. Only that desktop (or the one being
     * replaced) is registered/unregistered: leaving a detail screen is not a
     * toggle and never unregisters anything, and the monitor switch reads the
     * same map so the two surfaces always agree.
     */
    fun setNodeOfferingFor(instanceId: InstanceId, enabled: Boolean) {
        val toggle = toggleNodeOffering(_nodeOffering.value, instanceId, enabled)
        if (toggle.isNoOp) return
        viewModelScope.launch {
            _nodeOfferError.value = null
            toggle.unregister.forEach { replaced ->
                coordinatorRepository.nodeRegistration.unregisterAsNode(replaced)
                _nodeOffering.value = _nodeOffering.value - replaced
            }
            if (toggle.register == null) {
                _nodeOffering.value = toggle.next
                return@launch
            }
            // No optimistic "on": only a successful register may show the
            // switch as offering.
            _nodeOffering.value = _nodeOffering.value - instanceId
            coordinatorRepository.nodeRegistration.registerAsNode(instanceId)
                .onSuccess { _nodeOffering.value = _nodeOffering.value + (instanceId to true) }
                .onFailure {
                    _nodeOffering.value = _nodeOffering.value + (instanceId to false)
                    _nodeOfferError.value = it.message ?: "Could not offer as node"
                }
        }
    }

    /**
     * Drops one desktop's offering without touching another's: unregisters the
     * node only when that desktop was the registered one (close/unpair path).
     */
    private fun clearNodeOffering(instanceId: InstanceId) {
        val wasOffering = _nodeOffering.value[instanceId] == true
        if (_nodeOffering.value.containsKey(instanceId)) {
            _nodeOffering.value = _nodeOffering.value - instanceId
        }
        if (!wasOffering) return
        viewModelScope.launch { coordinatorRepository.nodeRegistration.unregisterAsNode(instanceId) }
    }

    fun dismissNodeOfferError() {
        _nodeOfferError.value = null
    }

    /**
     * Opens (or switches to) [instance]'s monitor session and starts its
     * polling. Up to [MAX_MONITOR_SESSIONS] desktops are monitored at once:
     * the visible one polls at 3 s, the others at 15 s while the monitor is
     * open (plan §2.5/§4.2). Re-opening an existing session keeps its runs,
     * cursor and failure streak instead of resetting them.
     */
    fun openMonitor(instance: PairedInstance, markUsed: Boolean = true) {
        val session = companionSessions.open(instance) ?: return
        savedStateHandle[KEY_MONITORED_INSTANCE_ID] = instance.instanceId.value
        // Monitoring is a "use": it stamps the durable active selection
        // (except for deep links, which must not move the chat selection).
        if (markUsed) markDesktopUsed(instance.instanceId)
        if (!companionSessions.isHeld(session.instanceId)) {
            companionSessions.acquire(session.instanceId)
            heldMonitorLeases.add(session.instanceId)
        }
        // The process-wide driver starts/owns this session's monitor and
        // needs-you loops from its lease; waking all sessions makes the newly
        // visible one speed up to 3 s and demoted ones slow to 15 s.
        companionDriver.wakeAll()
        // S4: negotiate the protocol version on connect so "update required"
        // (protocol §2.3) and auth-lost can actually surface.
        viewModelScope.launch { negotiateConnection(instance.instanceId) }
    }

    /** Switches the visible monitor chip; the poll cadences follow. */
    fun selectMonitorSession(instanceId: String) {
        if (!companionSessions.select(instanceId)) return
        savedStateHandle[KEY_MONITORED_INSTANCE_ID] = instanceId
        companionDriver.wakeAll()
    }

    /**
     * Closes the visible monitor session (back / its chip's X). Scoped to that
     * desktop: the other open sessions keep their jobs and state, and when any
     * remain the next one becomes visible instead of leaving the monitor.
     */
    fun closeMonitor() {
        val session = companionSessions.visibleSession() ?: return
        closeMonitorSession(session.instance.instanceId)
    }

    /** Closes exactly one desktop's monitor session (chip X / unpair). */
    fun closeMonitorSession(instanceId: InstanceId) {
        val id = instanceId.value
        val session = companionSessions.close(id) ?: return
        heldMonitorLeases.remove(id)
        // Node offering is per desktop (M7): closing one monitor never
        // unregisters another desktop's node.
        clearNodeOffering(instanceId)
        if (activeChat?.instanceId == id) closeChat()
        val visible = companionSessions.visibleSessionId.value
        if (visible != null) {
            savedStateHandle[KEY_MONITORED_INSTANCE_ID] = visible
            // The promoted session moves from the 15 s cadence to 3 s.
            companionSessions.sessions.value.forEach { it.requestWake() }
        } else {
            savedStateHandle.remove<String>(KEY_MONITORED_INSTANCE_ID)
            _runInjectInput.value = ""
            _runEditsResult.value = null
        }
    }

    /**
     * After process death / config change, reopen the monitor for the last
     * selected paired instance so the chat entry stays reachable (KMA-98).
     * Only the active desktop's monitor is restored: the other chips are
     * in-memory and reappear as "not opened" (plan §2.5).
     */
    private fun restoreMonitoredInstanceIfNeeded(paired: List<PairedInstance>) {
        if (companionSessions.sessions.value.isNotEmpty() || paired.isEmpty()) return
        val savedId = savedStateHandle.get<String>(KEY_MONITORED_INSTANCE_ID) ?: return
        // Applying the saved id once also stamps lastUsedAt, so the
        // selection survives the next cold start without saved state.
        val match = paired.firstOrNull { it.instanceId.value == savedId }
            ?: resolveActiveDesktop(paired)
            ?: paired.first()
        openMonitor(match)
    }

    /**
     * "Retry now" on the visible monitor: forget that session's failure
     * streak and backoff (including a parked auth-lost loop), mark the row
     * retrying and poll immediately. Other sessions are untouched.
     */
    fun reconnectMonitor() {
        val session = companionSessions.visibleSession() ?: return
        val instanceId = session.instance.instanceId
        session.resetFailures()
        session.authLost.value = false
        session.statusMessage.value = null
        updateMonitoredLink(instanceId) { previous ->
            (previous ?: CompanionLinkInfo()).copy(state = CompanionLinkState.RECONNECTING)
        }
        companionDriver.retry(instanceId.value)
        viewModelScope.launch { negotiateConnection(instanceId) }
    }

    /**
     * S4: run the existing protocol negotiation (GET /version, protocol §2.3)
     * against a desktop we're connecting to, then fold its answer into the
     * same link state the Companion rows and monitor use. This is what makes
     * UNSUPPORTED_VERSION ("update required") and AUTH_LOST visible instead
     * of staying inside the API's in-memory connection map.
     */
    private suspend fun negotiateConnection(instanceId: InstanceId) {
        val negotiated = runCatching {
            coordinatorRepository.negotiateProtocolVersion(instanceId)
        }.getOrNull() ?: return
        val state = coordinatorRepository.observeConnectionState(instanceId).first()
        val now = System.currentTimeMillis()
        when (state) {
            CoordinatorConnectionState.CONNECTED -> {
                updateMonitoredLink(instanceId) { linkAfterProbeSuccess(now) }
                runCatching {
                    coordinatorRepository.recordDesktopConnected(instanceId, negotiated.value)
                }
            }

            CoordinatorConnectionState.UNSUPPORTED_VERSION -> {
                val detail = unsupportedVersionDetail(negotiated)
                updateMonitoredLink(instanceId) { previous ->
                    linkWithVersionMismatch(previous, detail, now)
                }
                companionSessions.sessionFor(instanceId.value)?.statusMessage?.value = detail
            }

            CoordinatorConnectionState.AUTH_LOST -> markAuthLost(instanceId)

            CoordinatorConnectionState.CONNECTING,
            CoordinatorConnectionState.DISCONNECTED -> Unit
        }
    }

    fun openRunDetail(runId: String) {
        val session = companionSessions.visibleSession() ?: return
        val instanceId = session.instance.instanceId
        session.detailRunId = runId
        viewModelScope.launch {
            runCatching { coordinatorRepository.getRunDetail(instanceId, runId) }
                .onSuccess { session.runDetail.value = it }
                .onFailure { e -> session.statusMessage.value = describePollThrowable(e) }
        }
    }

    /**
     * Re-check the process-wide needs_you deep-link slot (notification tap
     * while already on this screen, or paired list arrived after the offer).
     * Safe to call from Fragment/Compose onResume.
     */
    fun consumeNeedsYouPending() {
        tryOpenPendingNeedsYou(_pairedInstances.value)
        maybeOpenPendingRemoteChat(_pairedInstances.value)
        // Same resume/entry hook consumes a chidori://pair deep link held by
        // MainActivity (phone Fragment and tablet detail pane both call this).
        consumePairingLinkPending()
    }

    /** Hub "Ask desktop" — open first paired monitor + remote chat. */
    private fun maybeOpenPendingRemoteChat(paired: List<PairedInstance>) {
        if (!ChidoriPendingOpen.takeOpenRemoteChat()) return
        if (paired.isEmpty()) {
            // Re-arm so a later pairing list emission can still open chat.
            ChidoriPendingOpen.openRemoteChat = true
            return
        }
        val target = companionSessions.visibleSession()?.instance
            ?: activeDesktop.value
            ?: paired.first()
        openMonitor(target)
        openChat()
    }

    /**
     * Open the paired monitor for [link] and select the run detail so
     * approve/reject is one tap from the notification (KMA-288 follow-on).
     * Does not touch pairing — only consumes an already-paired instance id.
     * The deep link opens the desktop it came from without moving the active
     * chat selection (plan §5.5), and a link whose desktop was unpaired in the
     * meantime is discarded instead of being held forever.
     */
    private fun tryOpenPendingNeedsYou(paired: List<PairedInstance>) {
        if (paired.isEmpty()) return
        val ids = paired.mapTo(mutableSetOf()) { it.instanceId.value }
        NeedsYouPendingHold.discardIfUnpaired(ids)
        val link = NeedsYouPendingHold.takeIfResolved(ids) ?: return
        val match = paired.firstOrNull { it.instanceId.value == link.instanceId } ?: return
        openMonitor(match, markUsed = false)
        openRunDetail(link.runId)
    }

    fun dismissRunDetail() {
        val session = companionSessions.visibleSession() ?: return
        session.detailRunId = null
        session.runDetail.value = null
        _runInjectInput.value = ""
    }

    fun onRunInjectInputChanged(value: String) {
        _runInjectInput.value = value
    }

    fun stopRun() {
        val session = companionSessions.visibleSession() ?: return
        val instanceId = session.instance.instanceId
        val runId = session.detailRunId ?: return
        if (_runControlInProgress.value) return
        viewModelScope.launch {
            _runControlInProgress.value = true
            runCatching { coordinatorRepository.cancelRun(instanceId, runId) }
                .onSuccess { refreshRunDetail(session, runId) }
                .onFailure { e -> session.statusMessage.value = describePollThrowable(e) }
            _runControlInProgress.value = false
        }
    }

    fun injectRunMessage() {
        val session = companionSessions.visibleSession() ?: return
        val instanceId = session.instance.instanceId
        val runId = session.detailRunId ?: return
        val text = _runInjectInput.value.trim()
        if (text.isEmpty() || _runControlInProgress.value) return
        viewModelScope.launch {
            _runControlInProgress.value = true
            runCatching { coordinatorRepository.injectRunMessage(instanceId, runId, text) }
                .onSuccess {
                    _runInjectInput.value = ""
                    refreshRunDetail(session, runId)
                }
                .onFailure { e -> session.statusMessage.value = describePollThrowable(e) }
            _runControlInProgress.value = false
        }
    }

    /**
     * Approve a paused workflow gate for the open run detail (KMA-288).
     * Prefer summary.workflowRunId (workflow-engine namespace); fall back to
     * companion runId only when the desktop has not yet linked the gate.
     */
    fun approveRunGate() {
        runGateAction { instanceId, runId ->
            val wfRunId = workflowRunIdForGate(runId)
            coordinatorRepository.approveRun(instanceId, runId, workflowRunId = wfRunId)
        }
    }

    /** Reject a paused workflow gate (explicit ack; never resumes) — KMA-288. */
    fun rejectRunGate() {
        runGateAction { instanceId, runId ->
            val wfRunId = workflowRunIdForGate(runId)
            coordinatorRepository.rejectRun(instanceId, runId, workflowRunId = wfRunId)
        }
    }

    /** Workflow-engine id from open detail / list row; else companion runId. */
    private fun workflowRunIdForGate(runId: String): String {
        val session = companionSessions.visibleSession()
        val fromDetail = session?.runDetail?.value?.summary
            ?.takeIf { it.runId == runId }
            ?.workflowRunId
            ?.takeIf { it.isNotBlank() }
        if (fromDetail != null) return fromDetail
        val fromList = session?.runs?.value
            ?.firstOrNull { it.runId == runId }
            ?.workflowRunId
            ?.takeIf { it.isNotBlank() }
        return fromList ?: runId
    }

    /**
     * Accept a proposed edit set for the open run (KMA-288). Companion detail
     * does not yet carry the edit list, so this posts an empty ApplyEditsRequest
     * (desktop applies no fabricated edits) and surfaces the response's
     * `applied` / `failed` lists in [runEditsResult] instead of discarding them.
     */
    fun acceptRunEdits() {
        runGateAction { instanceId, runId ->
            val result = coordinatorRepository.acceptRunEdits(
                instanceId,
                runId,
                ApplyEditsRequest(edits = emptyList()),
            )
            _runEditsResult.value = summarizeApplyEdits(result)
        }
    }

    /** Reject / drop a proposed edit set (KMA-288). */
    fun rejectRunEdits() {
        runGateAction { instanceId, runId ->
            coordinatorRepository.rejectRunEdits(instanceId, runId, ApplyEditsRequest(edits = emptyList()))
        }
    }

    fun dismissRunEditsResult() {
        _runEditsResult.value = null
    }

    private fun <T> runGateAction(block: suspend (InstanceId, String) -> T) {
        val session = companionSessions.visibleSession() ?: return
        val instanceId = session.instance.instanceId
        val runId = session.detailRunId ?: return
        if (_runControlInProgress.value) return
        viewModelScope.launch {
            _runControlInProgress.value = true
            runCatching { block(instanceId, runId) }
                .onSuccess {
                    refreshRunDetail(session, runId)
                    companionDriver.wake(session.instanceId)
                }
                .onFailure { e -> session.statusMessage.value = describePollThrowable(e) }
            _runControlInProgress.value = false
        }
    }

    private suspend fun refreshRunDetail(session: MonitorSession, runId: String) {
        runCatching { coordinatorRepository.getRunDetail(session.instance.instanceId, runId) }
            .onSuccess { session.runDetail.value = it }
    }

    // --- Remote chat (PRD.md §6.4) -----------------------------------------
    // Routed through the monitored instance's coordinator; the surface must
    // stay clearly distinct from on-device chat (different privacy
    // properties — PRD §6.4/§7). F1 adds a phone-only durable cache per
    // desktop so process death / surface switches keep the transcript; the
    // desktop still owns authoritative history on the wire.

    // One chat session per desktop (M4), keyed by instance id. The visible
    // session is mirrored into [_chatUi]; hidden sessions keep their messages,
    // draft and backoff without holding a socket.
    private val chatSessions = ChatSessionRegistry()
    private var activeChat: ChatSession? = null

    private val _chatUi = MutableStateFlow(ChatUiState())
    val chatUi: StateFlow<ChatUiState> = _chatUi.asStateFlow()

    fun onChatInputChanged(value: String) {
        val session = activeChat ?: return
        updateChat(session) { it.copy(input = value) }
    }

    /** Opens the chat surface for the currently monitored instance. */
    fun openChat() {
        val instance = companionSessions.visibleSession()?.instance ?: return
        openChatFor(instance)
    }

    private fun openChatFor(instance: PairedInstance) {
        markDesktopUsed(instance.instanceId)
        val current = activeChat
        if (current != null && current.instanceId == instance.instanceId.value) return
        // Switching desktops closes the previous socket but keeps that
        // desktop's conversation, draft and backoff for its next visit.
        current?.stopStreams()
        val session = chatSessions.sessionFor(instance)
        setActiveChat(session)
        restoreCachedChatHistory(session)
        startChatStreams(session)
        viewModelScope.launch { negotiateConnection(instance.instanceId) }
    }

    /**
     * F1: restores this desktop's cached transcript once per session, off the
     * main thread and best-effort. Draft, connection state and any live frames
     * already received are preserved; cached-only messages are marked so the
     * UI never claims they were freshly delivered.
     */
    private fun restoreCachedChatHistory(session: ChatSession) {
        if (session.historyRestoreStarted) return
        session.historyRestoreStarted = true
        val instanceId = session.instance.instanceId
        viewModelScope.launch {
            val cached = runCatching {
                withContext(Dispatchers.IO) { coordinatorRepository.loadRemoteChatHistory(instanceId) }
            }.getOrNull() ?: return@launch
            if (cached.isEmpty() || session.cacheInvalidated) return@launch
            updateChat(session) { current ->
                val merged = mergeRemoteChatHistory(cached, current.messages)
                current.copy(
                    messages = merged.messages,
                    cachedMessageIds = merged.cachedMessageIds,
                )
            }
        }
    }

    /** Mirrors the visible session into the UI snapshot; hidden sessions keep their own state. */
    private fun setActiveChat(session: ChatSession?) {
        activeChat = session
        _chatUi.value = session?.state?.value ?: ChatUiState()
    }

    private fun updateChat(session: ChatSession, transform: (ChatUiState) -> ChatUiState) {
        session.update(transform)
        if (session === activeChat) _chatUi.value = session.state.value
    }

    /** Keeps open sessions' records fresh and drops sessions for unpaired desktops. */
    private fun syncChatSessions(paired: List<PairedInstance>) {
        chatSessions.sync(paired)
        val active = activeChat
        if (active != null && chatSessions.get(active.instanceId) == null) {
            setActiveChat(null)
        } else {
            active?.let { _chatUi.value = it.state.value }
        }
    }

    /**
     * Owns one logical chat stream per desktop: collect the socket flow, and
     * when it drops reconnect with this session's exponential backoff + jitter
     * while the surface stays open (PRD §6.4). A 401/403 parks it as
     * auth-lost instead of retrying a token that can never work.
     */
    private fun startChatStreams(session: ChatSession) {
        val instance = session.instance
        session.connectionJob?.cancel()
        session.connectionJob = viewModelScope.launch {
            coordinatorRepository.observeConnectionState(instance.instanceId)
                .collect { state ->
                    updateChat(session) { it.copy(connectionState = state) }
                    when (state) {
                        CoordinatorConnectionState.CONNECTED -> {
                            session.backoff.reset()
                            updateChat(session) { it.copy(reconnectAttempt = 0, authLost = false) }
                        }

                        CoordinatorConnectionState.AUTH_LOST -> {
                            updateChat(session) { it.copy(authLost = true) }
                            markAuthLost(instance.instanceId)
                        }

                        else -> Unit
                    }
                }
        }
        session.streamJob?.cancel()
        while (session.wake.tryReceive().isSuccess) {
            // drop stale wake-ups from the previous socket
        }
        session.streamJob = viewModelScope.launch {
            while (isActive && activeChat === session) {
                runCatching {
                    coordinatorRepository.observeRemoteChat(instance.instanceId)
                        .collect { message ->
                            val toCache = coalesceRemoteChatForPersistence(
                                session.state.value.messages,
                                message,
                            )
                            updateChat(session) { current ->
                                val history = appendLiveRemoteChat(
                                    RemoteChatHistoryState(current.messages, current.cachedMessageIds),
                                    message,
                                )
                                current.copy(
                                    messages = history.messages,
                                    cachedMessageIds = history.cachedMessageIds,
                                    awaitingReply = if (!message.fromUser) {
                                        false
                                    } else {
                                        current.awaitingReply
                                    },
                                )
                            }
                            // Best-effort persistence off the main thread: a
                            // Room error must never fail a live chat stream.
                            viewModelScope.launch(Dispatchers.IO) {
                                if (!session.cacheInvalidated) {
                                    runCatching {
                                        coordinatorRepository.cacheRemoteChatMessage(
                                            session.instance.instanceId,
                                            toCache,
                                        )
                                    }
                                }
                            }
                        }
                }
                if (!isActive || activeChat !== session) break
                val current = session.state.value
                if (current.authLost ||
                    current.connectionState == CoordinatorConnectionState.AUTH_LOST
                ) {
                    updateChat(session) { it.copy(authLost = true) }
                    break
                }
                updateChat(session) {
                    it.copy(
                        reconnectAttempt = it.reconnectAttempt + 1,
                        connectionState = CoordinatorConnectionState.CONNECTING,
                    )
                }
                awaitChatDelay(session, session.backoff.nextDelayMillis())
            }
        }
    }

    private suspend fun awaitChatDelay(session: ChatSession, millis: Long) {
        if (millis <= 0L) return
        withTimeoutOrNull(millis) { session.wake.receive() }
    }

    /** "Retry now" on the chat reconnect banner: skip the remaining backoff. */
    fun retryChatNow() {
        val session = activeChat ?: return
        if (session.state.value.authLost) return
        session.backoff.reset()
        updateChat(session) { it.copy(reconnectAttempt = 0) }
        session.wake.trySend(Unit)
    }

    /**
     * Leaves the chat surface. The session (messages, draft, backoff) stays in
     * [chatSessions] so returning to this desktop restores it: navigating away
     * never loses a draft.
     */
    fun closeChat() {
        val session = activeChat ?: return
        session.stopStreams()
        setActiveChat(null)
    }

    /**
     * "Re-pair" from the monitor/chat auth-lost state: leave those surfaces
     * and run the existing code handshake against the stored endpoint, so the
     * pairing dialog is reachable again (same path as the row's Re-pair).
     */
    fun repairMonitoredPairing() {
        activeChat?.let { session ->
            val instance = session.instance
            closeChat()
            repairPairing(instance)
            return
        }
        val session = companionSessions.visibleSession() ?: return
        val instance = session.instance
        closeMonitorSession(instance.instanceId)
        repairPairing(instance)
    }

    /**
     * Sends the current input. Cleared only on a successful handoff to the
     * socket — on failure the draft stays in the input and the connection
     * banner tells the user why (never silently drop a message, PRD §6.4).
     */
    fun sendChatMessage() {
        val session = activeChat ?: return
        val text = session.state.value.input.trim()
        if (text.isEmpty()) return
        viewModelScope.launch {
            runCatching {
                coordinatorRepository.sendRemoteChatMessage(session.instance.instanceId, text)
            }.onSuccess {
                updateChat(session) { it.copy(input = "", awaitingReply = true) }
            }.onFailure {
                // Keep the draft; only the banner changes.
                updateChat(session) {
                    it.copy(
                        connectionState = CoordinatorConnectionState.DISCONNECTED,
                        awaitingReply = false,
                    )
                }
            }
        }
    }

    private companion object {
        const val KEY_MONITORED_INSTANCE_ID = "monitored-instance-id"

        // Companion link probing: one scheduler tick; the scheduler itself
        // enforces per-desktop cadence, backoff and the concurrency cap.
        const val PROBE_TICK_MILLIS = 1_000L

        // Visible "Connected" beat on the staged pairing sheet before it clears.
        const val CONNECTED_STAGE_VISIBLE_MILLIS = 1_200L
    }
}
