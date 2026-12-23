@file:OptIn(ExperimentalMaterial3Api::class)

package com.xdutsuay.chidori.coordinator.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.xdutsuay.chidori.R
import com.xdutsuay.chidori.coordinator.discovery.DiscoveryState
import com.xdutsuay.chidori.coordinator.model.AgentRunDetail
import com.xdutsuay.chidori.coordinator.model.AgentRunSummary
import com.xdutsuay.chidori.coordinator.model.CoordinatorStatus
import com.xdutsuay.chidori.coordinator.model.DiscoveredInstance
import com.xdutsuay.chidori.coordinator.model.InstanceId
import com.xdutsuay.chidori.coordinator.model.PairedInstance
import kotlinx.coroutines.delay

/** How long the "paired with X" confirmation stays before dismissing itself. */
private const val PAIRING_SUCCESS_VISIBLE_MILLIS = 5_000L

/**
 * Settings -> Chidori Desktop. v1 client-mode scope (PRD.md §6.2/§6.3/§6.4):
 * discover + pair with a chidori/lclreason desktop instance on the LAN (or
 * enter host:port manually), then monitor its coordinator and chat through
 * its attached model. All three surfaces render in place; see
 * ChidoriMonitorScreen's kdoc for why (tablet detail pane has no
 * NavController). Read/monitor + chat only — no run-triggering (protocol
 * §2.4).
 */
@Composable
fun ChidoriScreen(
    discoveredInstances: List<DiscoveredInstance>,
    pairedInstances: List<PairedInstance>,
    pairingInProgressFor: InstanceId?,
    pairingCodeEntryFor: InstanceId?,
    lastPairingError: String?,
    linkStates: Map<String, CompanionLinkInfo> = emptyMap(),
    activeDesktopId: String? = null,
    desktopDetail: PairedInstance? = null,
    discoveryState: DiscoveryState = DiscoveryState.IDLE,
    pairingConfirmInProgress: Boolean = false,
    pairingCodeError: String? = null,
    pairingSuccessMessage: String? = null,
    unpairConfirmFor: InstanceId? = null,
    manualHost: String,
    manualPort: String,
    monitoredInstance: PairedInstance?,
    monitorStatus: CoordinatorStatus?,
    monitorStatusMessage: String? = null,
    monitorRuns: List<AgentRunSummary>,
    monitorRunningSteps: Map<String, String> = emptyMap(),
    monitorLastUpdatedEpochMillis: Long? = null,
    monitorStale: Boolean = false,
    monitorAuthLost: Boolean = false,
    monitorRunDetail: AgentRunDetail?,
    monitorSessionTabs: List<MonitorSessionTab> = emptyList(),
    runInjectInput: String = "",
    runControlInProgress: Boolean = false,
    chatUi: ChatUiState = ChatUiState(),
    onManualHostChanged: (String) -> Unit,
    onManualPortChanged: (String) -> Unit,
    onBeginPairing: (DiscoveredInstance) -> Unit,
    onBeginManualPairing: () -> Unit,
    onConfirmPairingCode: (InstanceId, String) -> Unit,
    onDismissPairingCodeEntry: () -> Unit,
    onDismissPairingSuccess: () -> Unit = {},
    onUnpair: (InstanceId) -> Unit,
    onDismissUnpairConfirm: () -> Unit = {},
    onConfirmUnpair: () -> Unit = {},
    onReconnectLink: (PairedInstance) -> Unit = {},
    onRepairLink: (PairedInstance) -> Unit = {},
    onPairedInstanceClick: (PairedInstance) -> Unit,
    onDesktopDetailClose: () -> Unit = {},
    onSetActiveDesktop: (PairedInstance) -> Unit = {},
    onMonitorDesktop: (PairedInstance) -> Unit = {},
    onChatDesktop: (PairedInstance) -> Unit = {},
    onSelectMonitorSession: (String) -> Unit = {},
    onCloseMonitorSession: (String) -> Unit = {},
    onCloseMonitor: () -> Unit,
    onReconnectMonitor: () -> Unit = {},
    onRetryChat: () -> Unit = {},
    onRepairMonitored: () -> Unit = {},
    onRunClick: (AgentRunSummary) -> Unit,
    onDismissRunDetail: () -> Unit,
    onRunInjectInputChanged: (String) -> Unit = {},
    onStopRun: () -> Unit = {},
    onInjectRunMessage: () -> Unit = {},
    onApproveRunGate: () -> Unit = {},
    onRejectRunGate: () -> Unit = {},
    onAcceptRunEdits: () -> Unit = {},
    onRejectRunEdits: () -> Unit = {},
    onOpenChat: () -> Unit,
    onCloseChat: () -> Unit,
    onChatInputChanged: (String) -> Unit,
    onSendChat: () -> Unit,
    nodeOfferingForId: String? = null,
    nodeOfferSupported: Boolean = false,
    onNodeOfferingChange: (Boolean) -> Unit = {},
    onNodeOfferingForDesktop: (PairedInstance, Boolean) -> Unit = { _, _ -> },
    nodeOfferError: String? = null,
    onDismissNodeOfferError: () -> Unit = {},
    onDismissError: () -> Unit,
    onBackClick: () -> Unit,
) {
    // Back peels one layer at a time: chat -> monitor -> desktop detail -> leave the screen.
    val chatDesktop = chatUi.desktop
    BackHandler(enabled = chatUi.isOpen, onBack = onCloseChat)
    BackHandler(enabled = monitoredInstance != null && !chatUi.isOpen, onBack = onCloseMonitor)
    BackHandler(
        enabled = monitoredInstance == null && desktopDetail != null && !chatUi.isOpen,
        onBack = onDesktopDetailClose,
    )
    // Monitor chips: never offer a fourth session (plan §2.5's cap).
    val openableMonitorDesktops = if (monitorSessionTabs.size >= MAX_MONITOR_SESSIONS) {
        emptyList()
    } else {
        pairedInstances.filter { paired ->
            monitorSessionTabs.none { it.instanceId == paired.instanceId.value }
        }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        chatDesktop?.displayName
                            ?: monitoredInstance?.displayName
                            ?: desktopDetail?.displayName
                            ?: stringResource(R.string.chidori_desktop)
                    )
                },
                navigationIcon = {
                    IconButton(onClick = {
                        when {
                            chatUi.isOpen -> onCloseChat()
                            monitoredInstance != null -> onCloseMonitor()
                            desktopDetail != null -> onDesktopDetailClose()
                            else -> onBackClick()
                        }
                    }) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.back)
                        )
                    }
                },
                actions = {
                    if (monitoredInstance != null && !chatUi.isOpen) {
                        TextButton(onClick = onOpenChat) {
                            Text(stringResource(R.string.chidori_chat_action))
                        }
                    }
                },
            )
        }
    ) { padding ->
        val contentModifier = Modifier
            .fillMaxSize()
            .padding(padding)
        when {
            chatDesktop != null -> ChidoriChatContent(
                displayName = chatDesktop.displayName,
                messages = chatUi.messages,
                connectionState = chatUi.connectionState,
                input = chatUi.input,
                awaitingReply = chatUi.awaitingReply,
                showBackHeader = false,
                onInputChanged = onChatInputChanged,
                onSendClick = onSendChat,
                onClose = onCloseChat,
                reconnectAttempt = chatUi.reconnectAttempt,
                authLost = chatUi.authLost,
                onRetry = onRetryChat,
                onRepair = onRepairMonitored,
                modifier = contentModifier,
            )
            monitoredInstance != null -> ChidoriMonitorContent(
                displayName = monitoredInstance.displayName,
                address = "${monitoredInstance.lastKnownHost}:${monitoredInstance.lastKnownPort}",
                status = monitorStatus,
                statusMessage = monitorStatusMessage,
                runs = monitorRuns,
                runningSteps = monitorRunningSteps,
                lastUpdatedEpochMillis = monitorLastUpdatedEpochMillis,
                stale = monitorStale,
                authLost = monitorAuthLost,
                selectedRunDetail = monitorRunDetail,
                runInjectInput = runInjectInput,
                runControlInProgress = runControlInProgress,
                nodeOffering = nodeOfferingForId == monitoredInstance.instanceId.value,
                nodeOfferSupported = nodeOfferSupported,
                showBackHeader = false,
                sessionTabs = monitorSessionTabs,
                openableDesktops = openableMonitorDesktops,
                onSelectSession = onSelectMonitorSession,
                onCloseSession = onCloseMonitorSession,
                onOpenSession = onMonitorDesktop,
                onRunClick = onRunClick,
                onDismissRunDetail = onDismissRunDetail,
                onRunInjectInputChanged = onRunInjectInputChanged,
                onStopRun = onStopRun,
                onInjectRunMessage = onInjectRunMessage,
                onApproveRunGate = onApproveRunGate,
                onRejectRunGate = onRejectRunGate,
                onAcceptRunEdits = onAcceptRunEdits,
                onRejectRunEdits = onRejectRunEdits,
                onOpenChatClick = onOpenChat,
                onNodeOfferingChange = onNodeOfferingChange,
                onClose = onCloseMonitor,
                onReconnect = onReconnectMonitor,
                onRetryNow = onReconnectMonitor,
                onRepair = onRepairMonitored,
                modifier = contentModifier,
            )
            desktopDetail != null -> ChidoriDesktopDetailContent(
                instance = desktopDetail,
                link = linkStates[desktopDetail.instanceId.value],
                isActive = desktopDetail.instanceId.value == activeDesktopId,
                isPairing = pairingInProgressFor == desktopDetail.instanceId,
                nodeOffering = nodeOfferingForId == desktopDetail.instanceId.value,
                nodeOfferSupported = nodeOfferSupported,
                nowEpochMillis = System.currentTimeMillis(),
                onUseForChat = { onSetActiveDesktop(desktopDetail) },
                onMonitor = { onMonitorDesktop(desktopDetail) },
                onChat = { onChatDesktop(desktopDetail) },
                onNodeOfferingChange = { enabled -> onNodeOfferingForDesktop(desktopDetail, enabled) },
                onReconnect = { onReconnectLink(desktopDetail) },
                onRepair = { onRepairLink(desktopDetail) },
                onUnpair = { onUnpair(desktopDetail.instanceId) },
                modifier = contentModifier,
            )
            else -> ChidoriBody(
                discoveredInstances = discoveredInstances,
                pairedInstances = pairedInstances,
                linkStates = linkStates,
                activeDesktopId = activeDesktopId,
                discoveryState = discoveryState,
                pairingInProgressFor = pairingInProgressFor,
                pairingSuccessMessage = pairingSuccessMessage,
                manualHost = manualHost,
                manualPort = manualPort,
                onManualHostChanged = onManualHostChanged,
                onManualPortChanged = onManualPortChanged,
                onBeginPairing = onBeginPairing,
                onBeginManualPairing = onBeginManualPairing,
                onDismissPairingSuccess = onDismissPairingSuccess,
                onSetActiveDesktop = onSetActiveDesktop,
                onReconnectLink = onReconnectLink,
                onRepairLink = onRepairLink,
                onPairedInstanceClick = onPairedInstanceClick,
                modifier = contentModifier,
            )
        }
    }
    ChidoriDialogs(
        pairedInstances = pairedInstances,
        lastPairingError = lastPairingError,
        onDismissError = onDismissError,
        unpairConfirmFor = unpairConfirmFor,
        onDismissUnpairConfirm = onDismissUnpairConfirm,
        onConfirmUnpair = onConfirmUnpair,
        pairingCodeEntryFor = pairingCodeEntryFor,
        pairingConfirmInProgress = pairingConfirmInProgress,
        pairingCodeError = pairingCodeError,
        onConfirmPairingCode = onConfirmPairingCode,
        onDismissPairingCodeEntry = onDismissPairingCodeEntry,
        nodeOfferError = nodeOfferError,
        onDismissNodeOfferError = onDismissNodeOfferError,
    )
}

/**
 * The modal layer shared by the phone screen and the tablet detail pane:
 * pairing failures, unpair confirmation, code entry and node-offer errors
 * render on every surface (hub, desktop detail, monitor), not only the hub.
 */
@Composable
private fun ChidoriDialogs(
    pairedInstances: List<PairedInstance>,
    lastPairingError: String?,
    onDismissError: () -> Unit,
    unpairConfirmFor: InstanceId?,
    onDismissUnpairConfirm: () -> Unit,
    onConfirmUnpair: () -> Unit,
    pairingCodeEntryFor: InstanceId?,
    pairingConfirmInProgress: Boolean,
    pairingCodeError: String?,
    onConfirmPairingCode: (InstanceId, String) -> Unit,
    onDismissPairingCodeEntry: () -> Unit,
    nodeOfferError: String?,
    onDismissNodeOfferError: () -> Unit,
) {
    lastPairingError?.let { error ->
        AlertDialog(
            onDismissRequest = onDismissError,
            confirmButton = {
                TextButton(onClick = onDismissError) { Text(stringResource(android.R.string.ok)) }
            },
            title = { Text(stringResource(R.string.chidori_pairing_failed_title)) },
            text = { Text(error) },
        )
    }
    unpairConfirmFor?.let { instanceId ->
        UnpairConfirmDialog(
            displayName = pairedInstances.firstOrNull { it.instanceId == instanceId }?.displayName,
            onDismiss = onDismissUnpairConfirm,
            onConfirm = onConfirmUnpair,
        )
    }
    pairingCodeEntryFor?.let { instanceId ->
        PairingCodeDialog(
            confirmInProgress = pairingConfirmInProgress,
            errorText = pairingCodeError,
            onConfirm = { code -> onConfirmPairingCode(instanceId, code) },
            onDismiss = onDismissPairingCodeEntry,
        )
    }
    nodeOfferError?.let { err ->
        AlertDialog(
            onDismissRequest = onDismissNodeOfferError,
            title = { Text(stringResource(R.string.chidori_node_offer_title)) },
            text = { Text(err) },
            confirmButton = {
                TextButton(onClick = onDismissNodeOfferError) {
                    Text(stringResource(android.R.string.ok))
                }
            },
        )
    }
}

/**
 * Self-contained tablet detail-pane variant — owns its own [ChidoriViewModel]
 * (via the Compose `viewModel()` helper) the same way `FaqContent()` /
 * `PrivacyPolicyContent()` do, so `SettingsScreen`'s two-pane layout doesn't
 * need a `chidoriDetailContent` lambda threaded in from the Fragment.
 */
@Composable
fun ChidoriDetailContent(modifier: Modifier = Modifier) {
    val viewModel: ChidoriViewModel = viewModel()
    LaunchedEffect(Unit) {
        viewModel.consumeNeedsYouPending()
    }
    DisposableEffect(Unit) {
        viewModel.setCompanionLinksVisible(true)
        onDispose { viewModel.setCompanionLinksVisible(false) }
    }
    // Foreground-only reconnect: stop polling when the detail pane pauses and
    // resync as soon as it resumes (same hooks the phone Fragment uses).
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> viewModel.onForeground()
                Lifecycle.Event.ON_PAUSE -> viewModel.onBackground()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val discovered by viewModel.discoveredInstances.collectAsStateWithLifecycle()
    val paired by viewModel.pairedInstances.collectAsStateWithLifecycle()
    val manualHost by viewModel.manualHost.collectAsStateWithLifecycle()
    val manualPort by viewModel.manualPort.collectAsStateWithLifecycle()
    val pairingInProgressFor by viewModel.pairingInProgressFor.collectAsStateWithLifecycle()
    val pairingCodeEntryFor by viewModel.pairingCodeEntryFor.collectAsStateWithLifecycle()
    val lastPairingError by viewModel.lastPairingError.collectAsStateWithLifecycle()
    val linkStates by viewModel.linkStates.collectAsStateWithLifecycle()
    val activeDesktop by viewModel.activeDesktop.collectAsStateWithLifecycle()
    val desktopDetail by viewModel.desktopDetail.collectAsStateWithLifecycle()
    val discoveryState by viewModel.discoveryState.collectAsStateWithLifecycle()
    val pairingConfirmInProgress by viewModel.pairingConfirmInProgress.collectAsStateWithLifecycle()
    val pairingCodeError by viewModel.pairingCodeError.collectAsStateWithLifecycle()
    val pairingSuccessMessage by viewModel.pairingSuccessMessage.collectAsStateWithLifecycle()
    val unpairConfirmFor by viewModel.unpairConfirmFor.collectAsStateWithLifecycle()
    val monitoredInstance by viewModel.monitoredInstance.collectAsStateWithLifecycle()
    val monitorStatus by viewModel.monitorStatus.collectAsStateWithLifecycle()
    val monitorStatusMessage by viewModel.monitorStatusMessage.collectAsStateWithLifecycle()
    val monitorRuns by viewModel.monitorRuns.collectAsStateWithLifecycle()
    val monitorRunningSteps by viewModel.monitorRunningSteps.collectAsStateWithLifecycle()
    val monitorLastUpdatedEpochMillis by viewModel.monitorLastUpdatedEpochMillis.collectAsStateWithLifecycle()
    val monitorStale by viewModel.monitorStale.collectAsStateWithLifecycle()
    val monitorAuthLost by viewModel.monitorAuthLost.collectAsStateWithLifecycle()
    val monitorRunDetail by viewModel.monitorRunDetail.collectAsStateWithLifecycle()
    val monitorTabs by viewModel.monitorTabs.collectAsStateWithLifecycle()
    val runInjectInput by viewModel.runInjectInput.collectAsStateWithLifecycle()
    val runControlInProgress by viewModel.runControlInProgress.collectAsStateWithLifecycle()
    val chatUi by viewModel.chatUi.collectAsStateWithLifecycle()
    val nodeOfferingFor by viewModel.nodeOfferingFor.collectAsStateWithLifecycle()
    val nodeOfferSupported by viewModel.nodeOfferSupported.collectAsStateWithLifecycle()
    val nodeOfferError by viewModel.nodeOfferError.collectAsStateWithLifecycle()

    BackHandler(enabled = chatUi.isOpen, onBack = viewModel::closeChat)
    BackHandler(enabled = monitoredInstance != null && !chatUi.isOpen, onBack = viewModel::closeMonitor)
    BackHandler(
        enabled = monitoredInstance == null && desktopDetail != null && !chatUi.isOpen,
        onBack = viewModel::closeDesktopDetail,
    )

    val monitored = monitoredInstance
    val detail = desktopDetail
    val chatDesktop = chatUi.desktop
    // The detail pane's TopAppBar title is owned by SettingsScreen and stays
    // "Chidori Desktop", so the monitor/chat surfaces carry their own back header.
    when {
        chatDesktop != null -> ChidoriChatContent(
            displayName = chatDesktop.displayName,
            messages = chatUi.messages,
            connectionState = chatUi.connectionState,
            input = chatUi.input,
            awaitingReply = chatUi.awaitingReply,
            showBackHeader = true,
            onInputChanged = viewModel::onChatInputChanged,
            onSendClick = viewModel::sendChatMessage,
            onClose = viewModel::closeChat,
            reconnectAttempt = chatUi.reconnectAttempt,
            authLost = chatUi.authLost,
            onRetry = viewModel::retryChatNow,
            onRepair = viewModel::repairMonitoredPairing,
            modifier = modifier.fillMaxSize(),
        )
        monitored != null -> ChidoriMonitorContent(
            displayName = monitored.displayName,
            address = "${monitored.lastKnownHost}:${monitored.lastKnownPort}",
            status = monitorStatus,
            statusMessage = monitorStatusMessage,
            runs = monitorRuns,
            runningSteps = monitorRunningSteps,
            lastUpdatedEpochMillis = monitorLastUpdatedEpochMillis,
            stale = monitorStale,
            authLost = monitorAuthLost,
            selectedRunDetail = monitorRunDetail,
            runInjectInput = runInjectInput,
            runControlInProgress = runControlInProgress,
            nodeOffering = nodeOfferingFor == monitored.instanceId,
            nodeOfferSupported = nodeOfferSupported,
            showBackHeader = true,
            sessionTabs = monitorTabs,
            openableDesktops = if (monitorTabs.size >= MAX_MONITOR_SESSIONS) {
                emptyList()
            } else {
                paired.filter { p -> monitorTabs.none { it.instanceId == p.instanceId.value } }
            },
            onSelectSession = viewModel::selectMonitorSession,
            onCloseSession = { id -> viewModel.closeMonitorSession(InstanceId(id)) },
            onOpenSession = viewModel::openMonitor,
            onRunClick = { viewModel.openRunDetail(it.runId) },
            onDismissRunDetail = viewModel::dismissRunDetail,
            onRunInjectInputChanged = viewModel::onRunInjectInputChanged,
            onStopRun = viewModel::stopRun,
            onInjectRunMessage = viewModel::injectRunMessage,
            onApproveRunGate = viewModel::approveRunGate,
            onRejectRunGate = viewModel::rejectRunGate,
            onAcceptRunEdits = viewModel::acceptRunEdits,
            onRejectRunEdits = viewModel::rejectRunEdits,
            onOpenChatClick = viewModel::openChat,
            onNodeOfferingChange = viewModel::setNodeOffering,
            onClose = viewModel::closeMonitor,
            onReconnect = viewModel::reconnectMonitor,
            onRetryNow = viewModel::reconnectMonitor,
            onRepair = viewModel::repairMonitoredPairing,
            modifier = modifier.fillMaxSize(),
        )
        detail != null -> ChidoriDesktopDetailContent(
            instance = detail,
            link = linkStates[detail.instanceId.value],
            isActive = detail.instanceId == activeDesktop?.instanceId,
            isPairing = pairingInProgressFor == detail.instanceId,
            nodeOffering = nodeOfferingFor == detail.instanceId,
            nodeOfferSupported = nodeOfferSupported,
            nowEpochMillis = System.currentTimeMillis(),
            onUseForChat = { viewModel.setActiveDesktop(detail) },
            onMonitor = { viewModel.openMonitor(detail) },
            onChat = { viewModel.openChatForDesktop(detail) },
            onNodeOfferingChange = { enabled ->
                viewModel.setNodeOfferingFor(detail.instanceId, enabled)
            },
            onReconnect = { viewModel.reconnectLink(detail) },
            onRepair = { viewModel.repairPairing(detail) },
            onUnpair = { viewModel.requestUnpair(detail.instanceId) },
            modifier = modifier.fillMaxSize(),
        )
        else -> ChidoriBody(
            discoveredInstances = discovered,
            pairedInstances = paired,
            linkStates = linkStates,
            activeDesktopId = activeDesktop?.instanceId?.value,
            discoveryState = discoveryState,
            pairingInProgressFor = pairingInProgressFor,
            pairingSuccessMessage = pairingSuccessMessage,
            manualHost = manualHost,
            manualPort = manualPort,
            onManualHostChanged = viewModel::onManualHostChanged,
            onManualPortChanged = viewModel::onManualPortChanged,
            onBeginPairing = viewModel::beginPairing,
            onBeginManualPairing = viewModel::beginManualPairing,
            onDismissPairingSuccess = viewModel::dismissPairingSuccess,
            onSetActiveDesktop = viewModel::setActiveDesktop,
            onReconnectLink = viewModel::reconnectLink,
            onRepairLink = viewModel::repairPairing,
            onPairedInstanceClick = viewModel::openDesktopDetail,
            modifier = modifier.fillMaxSize(),
        )
    }
    ChidoriDialogs(
        pairedInstances = paired,
        lastPairingError = lastPairingError,
        onDismissError = viewModel::dismissError,
        unpairConfirmFor = unpairConfirmFor,
        onDismissUnpairConfirm = viewModel::dismissUnpairConfirm,
        onConfirmUnpair = viewModel::confirmUnpair,
        pairingCodeEntryFor = pairingCodeEntryFor,
        pairingConfirmInProgress = pairingConfirmInProgress,
        pairingCodeError = pairingCodeError,
        onConfirmPairingCode = viewModel::confirmPairingCode,
        onDismissPairingCodeEntry = viewModel::dismissPairingCodeEntry,
        nodeOfferError = nodeOfferError,
        onDismissNodeOfferError = viewModel::dismissNodeOfferError,
    )
}

@Composable
private fun ChidoriBody(
    discoveredInstances: List<DiscoveredInstance>,
    pairedInstances: List<PairedInstance>,
    linkStates: Map<String, CompanionLinkInfo>,
    activeDesktopId: String?,
    discoveryState: DiscoveryState,
    pairingInProgressFor: InstanceId?,
    pairingSuccessMessage: String?,
    manualHost: String,
    manualPort: String,
    onManualHostChanged: (String) -> Unit,
    onManualPortChanged: (String) -> Unit,
    onBeginPairing: (DiscoveredInstance) -> Unit,
    onBeginManualPairing: () -> Unit,
    onDismissPairingSuccess: () -> Unit,
    onSetActiveDesktop: (PairedInstance) -> Unit,
    onReconnectLink: (PairedInstance) -> Unit,
    onRepairLink: (PairedInstance) -> Unit,
    onPairedInstanceClick: (PairedInstance) -> Unit,
    modifier: Modifier = Modifier,
) {
    val summary = summarizeCompanionLink(
        pairingInProgress = pairingInProgressFor != null,
        pairedCount = pairedInstances.size,
        links = summaryLinks(pairedInstances, linkStates, pairingInProgressFor),
    )
    val counts = desktopCounts(pairedInstances, linkStates, pairingInProgressFor)
    val nearby = discoveredInstances.filter { discovered ->
        pairedInstances.none { it.instanceId == discovered.instanceId }
    }
    val nowEpochMillis = System.currentTimeMillis()

    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        Text(
            text = stringResource(R.string.chidori_desktop_intro),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))

        // With nothing paired and discovery failed there is no aggregate to
        // summarize; the Nearby section already carries the failure hint.
        if (pairedInstances.isNotEmpty() || discoveryState != DiscoveryState.FAILED) {
            CompanionAggregateHeader(
                summary = summary,
                counts = counts,
                nearbyCount = nearby.size,
            )
        }

        pairingSuccessMessage?.let { message ->
            LaunchedEffect(message) {
                delay(PAIRING_SUCCESS_VISIBLE_MILLIS)
                onDismissPairingSuccess()
            }
            Spacer(Modifier.height(8.dp))
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }

        Spacer(Modifier.height(24.dp))

        Text(
            text = stringResource(R.string.chidori_paired_section),
            style = MaterialTheme.typography.titleMedium,
        )
        Spacer(Modifier.height(8.dp))
        if (pairedInstances.isEmpty()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = stringResource(R.string.chidori_no_desktops_paired),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
        } else {
            pairedInstances.forEach { paired ->
                PairedInstanceRow(
                    paired = paired,
                    link = linkStates[paired.instanceId.value],
                    isActive = paired.instanceId.value == activeDesktopId,
                    isPairing = pairingInProgressFor == paired.instanceId,
                    nowEpochMillis = nowEpochMillis,
                    onClick = { onPairedInstanceClick(paired) },
                    onSelectActive = { onSetActiveDesktop(paired) },
                    onReconnect = { onReconnectLink(paired) },
                    onRepair = { onRepairLink(paired) },
                )
                Spacer(Modifier.height(8.dp))
            }
        }
        Spacer(Modifier.height(16.dp))

        Text(
            text = stringResource(R.string.chidori_discovered_section),
            style = MaterialTheme.typography.titleMedium,
        )
        Spacer(Modifier.height(8.dp))
        when {
            discoveryState == DiscoveryState.FAILED -> Text(
                text = stringResource(R.string.chidori_discovery_failed),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
            nearby.isEmpty() -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(
                        if (discoveryState == DiscoveryState.ACTIVE) {
                            R.string.chidori_discovering
                        } else {
                            R.string.chidori_discovery_starting
                        }
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            else -> nearby.forEach { instance ->
                DiscoveredInstanceRow(
                    instance = instance,
                    isPairing = pairingInProgressFor == instance.instanceId,
                    onPairClick = { onBeginPairing(instance) },
                )
                Spacer(Modifier.height(8.dp))
            }
        }

        Spacer(Modifier.height(24.dp))
        Text(
            text = stringResource(R.string.chidori_manual_section),
            style = MaterialTheme.typography.titleMedium,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.chidori_manual_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = manualHost,
                onValueChange = onManualHostChanged,
                label = { Text(stringResource(R.string.chidori_manual_host)) },
                singleLine = true,
                modifier = Modifier.weight(2f),
            )
            Spacer(Modifier.width(8.dp))
            OutlinedTextField(
                value = manualPort,
                onValueChange = onManualPortChanged,
                label = { Text(stringResource(R.string.chidori_manual_port)) },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(8.dp))
        Button(
            // The code-entry dialog opens off pairingCodeEntryFor once
            // /pairing/begin actually succeeds — same as discovered
            // pairing — so a failed begin can't strand a dialog whose
            // codes can never match.
            onClick = onBeginManualPairing,
            enabled = manualHost.isNotBlank() && manualPort.isNotBlank() && pairingInProgressFor == null,
            modifier = Modifier.align(Alignment.End),
        ) {
            Text(stringResource(R.string.chidori_pair))
        }
    }
}

/**
 * Aggregate line above the paired list: one summary word (reusing
 * [summarizeCompanionLink]) plus honest counts, so a single green dot never
 * implies every desktop is fine.
 */
@Composable
private fun CompanionAggregateHeader(
    summary: CompanionLinkState,
    counts: DesktopCounts,
    nearbyCount: Int,
) {
    val color = companionStateColor(summary)
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LinkDot(color)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(companionStateLabel(summary)),
                    style = MaterialTheme.typography.titleSmall,
                    color = color,
                )
                Text(
                    text = aggregateLine(counts, nearbyCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun aggregateLine(counts: DesktopCounts, nearbyCount: Int): String {
    if (counts.total == 0) {
        return if (nearbyCount > 0) {
            stringResource(R.string.chidori_found_nearby, nearbyCount)
        } else {
            stringResource(R.string.chidori_discovering)
        }
    }
    val parts = buildList {
        add(
            pluralStringResource(
                R.plurals.chidori_desktops_online,
                counts.total,
                counts.online,
                counts.total,
            )
        )
        if (counts.needsRepair > 0) {
            add(
                pluralStringResource(
                    R.plurals.chidori_desktops_need_repair,
                    counts.needsRepair,
                    counts.needsRepair,
                )
            )
        }
        if (counts.updateRequired > 0) {
            add(stringResource(R.string.chidori_desktops_update_required, counts.updateRequired))
        }
        if (counts.reconnecting > 0) {
            add(stringResource(R.string.chidori_desktops_reconnecting, counts.reconnecting))
        }
    }
    return parts.joinToString(" · ")
}


@Composable
private fun PairedInstanceRow(
    paired: PairedInstance,
    link: CompanionLinkInfo?,
    isActive: Boolean,
    isPairing: Boolean,
    nowEpochMillis: Long,
    onClick: () -> Unit,
    onSelectActive: () -> Unit,
    onReconnect: () -> Unit,
    onRepair: () -> Unit,
) {
    // Tapping the row body opens the desktop detail; the radio and the quick
    // action consume their own clicks.
    val row = desktopRowState(paired, link, isPairing)
    val color = companionStateColor(row.state)
    val chipText = linkChipLabel(
        state = row.state,
        consecutiveFailures = link?.consecutiveFailures ?: 0,
        protocolVersion = paired.lastProtocolVersion,
        requiresRepairRecord = row.requiresRepairRecord,
        isPairing = row.isPairing,
        hasProbe = row.hasProbe,
    )
    val metadata = desktopMetadata(paired, nowEpochMillis)
    val selectDescription = stringResource(R.string.chidori_select_active_desktop, paired.displayName)
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(
                selected = isActive,
                onClick = onSelectActive,
                modifier = Modifier.semantics { contentDescription = selectDescription },
            )
            Spacer(Modifier.width(4.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(paired.displayName, style = MaterialTheme.typography.bodyLarge)
                Text(
                    text = "${paired.lastKnownHost}:${paired.lastKnownPort}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                LinkChip(text = chipText, color = color, desktopName = paired.displayName)
                if (!metadata.isEmpty) {
                    Spacer(Modifier.height(4.dp))
                    // The chip already names the version when connected.
                    DesktopMetadataText(
                        metadata = if (row.state == CompanionLinkState.CONNECTED) {
                            metadata.copy(protocolVersion = null)
                        } else {
                            metadata
                        },
                    )
                }
                val detail = link?.detail
                if (!detail.isNullOrBlank() &&
                    (row.state == CompanionLinkState.ERROR ||
                        row.state == CompanionLinkState.UPDATE_REQUIRED)
                ) {
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            when {
                row.needsRepair -> TextButton(onClick = onRepair) {
                    Text(stringResource(R.string.chidori_repair))
                }
                row.canReconnect -> TextButton(onClick = onReconnect) {
                    Text(stringResource(R.string.chidori_reconnect))
                }
            }
        }
    }
}

@Composable
private fun DiscoveredInstanceRow(
    instance: DiscoveredInstance,
    isPairing: Boolean,
    onPairClick: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Outlined.Wifi,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(instance.displayName, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        text = "${instance.host}:${instance.port}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Button(onClick = onPairClick, enabled = !isPairing) {
                Text(
                    if (isPairing) {
                        stringResource(R.string.chidori_pairing_in_progress)
                    } else {
                        stringResource(R.string.chidori_pair)
                    }
                )
            }
        }
    }
}

@Composable
private fun PairingCodeDialog(
    confirmInProgress: Boolean,
    errorText: String?,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var code by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { if (!confirmInProgress) onDismiss() },
        icon = { Icon(Icons.Outlined.CheckCircle, contentDescription = null) },
        title = { Text(stringResource(R.string.chidori_enter_code_title)) },
        text = {
            Column {
                Text(stringResource(R.string.chidori_enter_code_body))
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = code,
                    onValueChange = { code = it.filter { c -> c.isDigit() } },
                    singleLine = true,
                    enabled = !confirmInProgress,
                    isError = errorText != null,
                    label = { Text(stringResource(R.string.chidori_pairing_code)) },
                )
                if (errorText != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = errorText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(code) },
                enabled = code.isNotBlank() && !confirmInProgress,
            ) {
                if (confirmInProgress) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Text(stringResource(R.string.chidori_confirm))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !confirmInProgress) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
private fun UnpairConfirmDialog(
    displayName: String?,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.chidori_unpair_confirm_title)) },
        text = {
            Text(
                if (displayName != null) {
                    stringResource(R.string.chidori_unpair_confirm_body, displayName)
                } else {
                    stringResource(R.string.chidori_unpair_confirm_body_generic)
                }
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(stringResource(R.string.chidori_unpair)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}
