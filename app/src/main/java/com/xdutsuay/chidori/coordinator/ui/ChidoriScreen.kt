@file:OptIn(ExperimentalMaterial3Api::class)

package com.xdutsuay.chidori.coordinator.ui

import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.animation.Crossfade
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.xdutsuay.chidori.R
import com.xdutsuay.chidori.theme.rememberMotionEnabled
import com.xdutsuay.chidori.coordinator.discovery.DiscoveryState
import com.xdutsuay.chidori.coordinator.model.AgentRunDetail
import com.xdutsuay.chidori.coordinator.model.AgentRunSummary
import com.xdutsuay.chidori.coordinator.model.CoordinatorStatus
import com.xdutsuay.chidori.coordinator.model.DiscoveredInstance
import com.xdutsuay.chidori.coordinator.model.InstanceId
import com.xdutsuay.chidori.coordinator.model.PairedInstance
import com.xdutsuay.chidori.coordinator.model.PairingState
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
    lastPairingError: String?,
    linkStates: Map<String, CompanionLinkInfo> = emptyMap(),
    activeDesktopId: String? = null,
    desktopDetail: PairedInstance? = null,
    discoveryState: DiscoveryState = DiscoveryState.IDLE,
    pairingSheet: PairingSheetState = PairingSheetState.Hidden,
    pairingSuccessMessage: String? = null,
    unpairConfirmFor: InstanceId? = null,
    manualHost: String,
    manualPort: String,
    pairingLinkInput: String = "",
    pairingLinkError: String? = null,
    pendingReplaceLinkName: String? = null,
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
    runEditsResult: EditsResultSummary? = null,
    chatUi: ChatUiState = ChatUiState(),
    onManualHostChanged: (String) -> Unit,
    onManualPortChanged: (String) -> Unit,
    onPairingLinkInputChanged: (String) -> Unit = {},
    onAcceptPairingLink: (String) -> Unit = {},
    onConfirmReplaceLink: () -> Unit = {},
    onDismissReplaceLink: () -> Unit = {},
    onBeginPairing: (DiscoveredInstance) -> Unit,
    onBeginManualPairing: () -> Unit,
    onConfirmPairingCode: (InstanceId, String) -> Unit,
    onDismissPairingSheet: () -> Unit = {},
    onCancelPairing: (InstanceId) -> Unit = {},
    onResumePairing: (PairedInstance) -> Unit = {},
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
    onDismissRunEditsResult: () -> Unit = {},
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
    // S6b QR scanner (defaults keep every existing caller/snapshot backward compatible).
    qrScannerVisible: Boolean = false,
    qrCameraAvailable: Boolean = true,
    onOpenQrScanner: () -> Unit = {},
    onCloseQrScanner: () -> Unit = {},
    onAcceptScannedPairingPayload: (String) -> Unit = {},
) {
    // Back peels one layer at a time: chat -> monitor -> desktop detail -> leave the screen.
    val chatDesktop = chatUi.desktop
    BackHandler(enabled = chatUi.isOpen, onBack = onCloseChat)
    BackHandler(enabled = monitoredInstance != null && !chatUi.isOpen, onBack = onCloseMonitor)
    BackHandler(
        enabled = monitoredInstance == null && desktopDetail != null && !chatUi.isOpen,
        onBack = onDesktopDetailClose,
    )
    // The staged pairing sheet owns back while it is open (registered last so
    // it takes precedence over monitor/detail/chat handlers).
    BackHandler(
        enabled = pairingSheet is PairingSheetState.Active,
        onBack = onDismissPairingSheet,
    )
    // The scanner is the topmost layer while open (registered last so it wins).
    BackHandler(enabled = qrScannerVisible, onBack = onCloseQrScanner)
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
                cachedMessageIds = chatUi.cachedMessageIds,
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
                recovery = pairingRecoveryFor(
                    desktopDetail,
                    (pairingSheet as? PairingSheetState.Active)?.target?.instanceId,
                ),
                onResumePairing = { onResumePairing(desktopDetail) },
                onCancelPairing = { onCancelPairing(desktopDetail.instanceId) },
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
                pairingSheet = pairingSheet,
                pairingSuccessMessage = pairingSuccessMessage,
                manualHost = manualHost,
                manualPort = manualPort,
                pairingLinkInput = pairingLinkInput,
                pairingLinkError = pairingLinkError,
                onManualHostChanged = onManualHostChanged,
                onManualPortChanged = onManualPortChanged,
                onPairingLinkInputChanged = onPairingLinkInputChanged,
                onAcceptPairingLink = onAcceptPairingLink,
                qrCameraAvailable = qrCameraAvailable,
                onOpenQrScanner = onOpenQrScanner,
                onBeginPairing = onBeginPairing,
                onBeginManualPairing = onBeginManualPairing,
                onResumePairing = onResumePairing,
                onCancelPairing = onCancelPairing,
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
        pendingReplaceLinkName = pendingReplaceLinkName,
        onConfirmReplaceLink = onConfirmReplaceLink,
        onDismissReplaceLink = onDismissReplaceLink,
        pairingSheet = pairingSheet,
        onConfirmPairingCode = onConfirmPairingCode,
        onDismissPairingSheet = onDismissPairingSheet,
        onCancelPairing = onCancelPairing,
        nodeOfferError = nodeOfferError,
        onDismissNodeOfferError = onDismissNodeOfferError,
    )
    if (qrScannerVisible) {
        PairingQrScanner(
            onDismiss = onCloseQrScanner,
            onPayloadDecoded = onAcceptScannedPairingPayload,
            onPasteLinkInstead = {
                onCloseQrScanner()
                onPairingLinkInputChanged("")
            },
            linkError = pairingLinkError,
            qrCameraAvailable = qrCameraAvailable,
        )
    }
}

/**
 * The modal layer shared by the phone screen and the tablet detail pane:
 * pairing failures, unpair confirmation, the staged pairing sheet and
 * node-offer errors render on every surface (hub, desktop detail, monitor).
 */
@Composable
private fun ChidoriDialogs(
    pairedInstances: List<PairedInstance>,
    lastPairingError: String?,
    onDismissError: () -> Unit,
    unpairConfirmFor: InstanceId?,
    onDismissUnpairConfirm: () -> Unit,
    onConfirmUnpair: () -> Unit,
    pendingReplaceLinkName: String? = null,
    onConfirmReplaceLink: () -> Unit = {},
    onDismissReplaceLink: () -> Unit = {},
    pairingSheet: PairingSheetState,
    onConfirmPairingCode: (InstanceId, String) -> Unit,
    onDismissPairingSheet: () -> Unit,
    onCancelPairing: (InstanceId) -> Unit,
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
    // Spec §2.2(7): never silently overwrite an existing PAIRED token.
    pendingReplaceLinkName?.let { name ->
        AlertDialog(
            onDismissRequest = onDismissReplaceLink,
            title = { Text(stringResource(R.string.pairing_link_replace_title)) },
            text = { Text(stringResource(R.string.pairing_link_replace_body, name)) },
            confirmButton = {
                TextButton(
                    onClick = onConfirmReplaceLink,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.pairing_link_replace_action))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = onDismissReplaceLink,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
    (pairingSheet as? PairingSheetState.Active)?.let { sheet ->
        PairingSheetDialog(
            sheet = sheet,
            onConfirm = { code -> onConfirmPairingCode(sheet.target.instanceId, code) },
            onDismiss = onDismissPairingSheet,
            onCancel = { onCancelPairing(sheet.target.instanceId) },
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
    val pairingLinkInput by viewModel.pairingLinkInput.collectAsStateWithLifecycle()
    val pairingLinkError by viewModel.pairingLinkError.collectAsStateWithLifecycle()
    val pendingReplaceLinkName by viewModel.pendingReplaceLinkName.collectAsStateWithLifecycle()
    val pairingInProgressFor by viewModel.pairingInProgressFor.collectAsStateWithLifecycle()
    val pairingSheet by viewModel.pairingSheet.collectAsStateWithLifecycle()
    val lastPairingError by viewModel.lastPairingError.collectAsStateWithLifecycle()
    val linkStates by viewModel.linkStates.collectAsStateWithLifecycle()
    val activeDesktop by viewModel.activeDesktop.collectAsStateWithLifecycle()
    val desktopDetail by viewModel.desktopDetail.collectAsStateWithLifecycle()
    val discoveryState by viewModel.discoveryState.collectAsStateWithLifecycle()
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
    val runEditsResult by viewModel.runEditsResult.collectAsStateWithLifecycle()
    val chatUi by viewModel.chatUi.collectAsStateWithLifecycle()
    val nodeOfferingFor by viewModel.nodeOfferingFor.collectAsStateWithLifecycle()
    val nodeOfferSupported by viewModel.nodeOfferSupported.collectAsStateWithLifecycle()
    val nodeOfferError by viewModel.nodeOfferError.collectAsStateWithLifecycle()
    val qrScannerVisible by viewModel.qrScannerVisible.collectAsStateWithLifecycle()
    val detailContext = LocalContext.current
    val qrCameraAvailable = remember(detailContext) {
        detailContext.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
    }

    BackHandler(enabled = chatUi.isOpen, onBack = viewModel::closeChat)
    BackHandler(enabled = monitoredInstance != null && !chatUi.isOpen, onBack = viewModel::closeMonitor)
    BackHandler(
        enabled = monitoredInstance == null && desktopDetail != null && !chatUi.isOpen,
        onBack = viewModel::closeDesktopDetail,
    )
    BackHandler(
        enabled = pairingSheet is PairingSheetState.Active,
        onBack = viewModel::dismissPairingSheet,
    )
    BackHandler(enabled = qrScannerVisible, onBack = viewModel::closeQrScanner)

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
            cachedMessageIds = chatUi.cachedMessageIds,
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
            runEditsResult = runEditsResult,
            onDismissRunEditsResult = viewModel::dismissRunEditsResult,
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
            recovery = pairingRecoveryFor(
                detail,
                (pairingSheet as? PairingSheetState.Active)?.target?.instanceId,
            ),
            onResumePairing = { viewModel.resumePairing(detail) },
            onCancelPairing = { viewModel.cancelPairing(detail.instanceId) },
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
            pairingSheet = pairingSheet,
            pairingSuccessMessage = pairingSuccessMessage,
            manualHost = manualHost,
            manualPort = manualPort,
            pairingLinkInput = pairingLinkInput,
            pairingLinkError = pairingLinkError,
            onManualHostChanged = viewModel::onManualHostChanged,
            onManualPortChanged = viewModel::onManualPortChanged,
            onPairingLinkInputChanged = viewModel::onPairingLinkInputChanged,
            onAcceptPairingLink = viewModel::acceptPairingLink,
            qrCameraAvailable = qrCameraAvailable,
            onOpenQrScanner = viewModel::openQrScanner,
            onBeginPairing = viewModel::beginPairing,
            onBeginManualPairing = viewModel::beginManualPairing,
            onResumePairing = viewModel::resumePairing,
            onCancelPairing = viewModel::cancelPairing,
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
        pendingReplaceLinkName = pendingReplaceLinkName,
        onConfirmReplaceLink = viewModel::confirmReplacePairingLink,
        onDismissReplaceLink = viewModel::dismissReplacePairingLink,
        pairingSheet = pairingSheet,
        onConfirmPairingCode = viewModel::confirmPairingCode,
        onDismissPairingSheet = viewModel::dismissPairingSheet,
        onCancelPairing = viewModel::cancelPairing,
        nodeOfferError = nodeOfferError,
        onDismissNodeOfferError = viewModel::dismissNodeOfferError,
    )
    if (qrScannerVisible) {
        PairingQrScanner(
            onDismiss = viewModel::closeQrScanner,
            onPayloadDecoded = viewModel::acceptScannedPairingPayload,
            onPasteLinkInstead = {
                viewModel.closeQrScanner()
                viewModel.onPairingLinkInputChanged("")
            },
            linkError = pairingLinkError,
            qrCameraAvailable = qrCameraAvailable,
        )
    }
}

@Composable
private fun ChidoriBody(
    discoveredInstances: List<DiscoveredInstance>,
    pairedInstances: List<PairedInstance>,
    linkStates: Map<String, CompanionLinkInfo>,
    activeDesktopId: String?,
    discoveryState: DiscoveryState,
    pairingInProgressFor: InstanceId?,
    pairingSheet: PairingSheetState,
    pairingSuccessMessage: String?,
    manualHost: String,
    manualPort: String,
    pairingLinkInput: String = "",
    pairingLinkError: String? = null,
    onManualHostChanged: (String) -> Unit,
    onManualPortChanged: (String) -> Unit,
    onPairingLinkInputChanged: (String) -> Unit = {},
    onAcceptPairingLink: (String) -> Unit = {},
    onBeginPairing: (DiscoveredInstance) -> Unit,
    onBeginManualPairing: () -> Unit,
    onResumePairing: (PairedInstance) -> Unit,
    onCancelPairing: (InstanceId) -> Unit,
    onDismissPairingSuccess: () -> Unit,
    onSetActiveDesktop: (PairedInstance) -> Unit,
    onReconnectLink: (PairedInstance) -> Unit,
    onRepairLink: (PairedInstance) -> Unit,
    onPairedInstanceClick: (PairedInstance) -> Unit,
    modifier: Modifier = Modifier,
    qrCameraAvailable: Boolean = true,
    onOpenQrScanner: () -> Unit = {},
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
    val activePairingFor = (pairingSheet as? PairingSheetState.Active)?.target?.instanceId
    val recoverablePairings = pairedInstances.filter { pairingRecoveryFor(it, activePairingFor).isAvailable }
    val nowEpochMillis = System.currentTimeMillis()

    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        Text(
            text = stringResource(R.string.chidori_desktop_intro),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))

        // With nothing paired there is no aggregate to summarize: the Nearby
        // section already carries the discovery / failure state without
        // repeating "Looking for chidori instances…" twice.
        if (pairedInstances.isNotEmpty()) {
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
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        }

        // PAIRING_IN_PROGRESS rows left by a dismissed sheet or an app
        // restart used to be a dead end with only Unpair. Both recovery
        // paths use existing wire endpoints only (S2).
        recoverablePairings.forEach { unfinished ->
            val recovery = pairingRecoveryFor(unfinished, activePairingFor)
            Spacer(Modifier.height(8.dp))
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { liveRegion = LiveRegionMode.Polite },
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = stringResource(
                            R.string.chidori_pairing_resume_title,
                            unfinished.displayName,
                        ),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = stringResource(R.string.chidori_pairing_resume_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (recovery.canResume) {
                            TextButton(
                                onClick = { onResumePairing(unfinished) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(stringResource(R.string.chidori_pairing_resume_action))
                            }
                        }
                        if (recovery.canCancel) {
                            TextButton(
                                onClick = { onCancelPairing(unfinished.instanceId) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(stringResource(R.string.chidori_pairing_cancel_action))
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(24.dp))

        CompanionSectionHeader(
            title = stringResource(R.string.chidori_paired_section),
            trailing = if (pairedInstances.isEmpty()) {
                null
            } else {
                pluralStringResource(
                    R.plurals.chidori_desktops_count,
                    pairedInstances.size,
                    pairedInstances.size,
                )
            },
        )
        Spacer(Modifier.height(8.dp))
        if (pairedInstances.isEmpty()) {
            NoPairedDesktopsCard()
        } else {
            pairedInstances.forEach { paired ->
                PairedInstanceRow(
                    paired = paired,
                    link = linkStates[paired.instanceId.value],
                    isActive = paired.instanceId.value == activeDesktopId,
                    isPairing = pairingInProgressFor == paired.instanceId ||
                        paired.pairingState == PairingState.PAIRING_IN_PROGRESS,
                    nowEpochMillis = nowEpochMillis,
                    onClick = { onPairedInstanceClick(paired) },
                    onSelectActive = { onSetActiveDesktop(paired) },
                    onReconnect = { onReconnectLink(paired) },
                    onRepair = { onRepairLink(paired) },
                )
                Spacer(Modifier.height(8.dp))
            }
        }
        Spacer(Modifier.height(20.dp))

        CompanionSectionHeader(
            title = stringResource(R.string.chidori_discovered_section),
            trailing = if (nearby.isEmpty()) null else stringResource(R.string.chidori_found_nearby, nearby.size),
        )
        Spacer(Modifier.height(8.dp))
        when {
            discoveryState == DiscoveryState.FAILED -> DiscoveryFailedCard()
            nearby.isEmpty() -> DiscoveryProgressCard(
                starting = discoveryState == DiscoveryState.STARTING,
            )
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
            // The staged sheet only reaches Enter code once /pairing/begin
            // succeeds — same as discovered pairing — so a failed begin
            // can't strand a dialog whose codes can never match.
            onClick = onBeginManualPairing,
            enabled = manualHost.isNotBlank() && manualPort.isNotBlank() && pairingInProgressFor == null,
            modifier = Modifier
                .align(Alignment.End)
                .heightIn(min = 48.dp),
        ) {
            Text(stringResource(R.string.chidori_pair))
        }

        // S6a: paste a one-time desktop link (or open a chidori://pair deep
        // link). Both share ChidoriViewModel.acceptPairingLink.
        val linkFieldDescription = stringResource(R.string.pairing_link_field_description)
        Spacer(Modifier.height(16.dp))
        Text(
            text = stringResource(R.string.pairing_link_paste_label),
            style = MaterialTheme.typography.titleSmall,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.pairing_link_paste_helper),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = pairingLinkInput,
            onValueChange = onPairingLinkInputChanged,
            label = { Text(stringResource(R.string.pairing_link_paste_label)) },
            placeholder = {
                Text(
                    text = stringResource(R.string.pairing_link_paste_hint),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            singleLine = true,
            isError = pairingLinkError != null,
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = linkFieldDescription },
        )
        pairingLinkError?.let { error ->
            val errorDescription = stringResource(R.string.pairing_link_error_description, error)
            Text(
                text = error,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .padding(top = 4.dp)
                    .semantics {
                        liveRegion = LiveRegionMode.Assertive
                        contentDescription = errorDescription
                    },
            )
        }
        Spacer(Modifier.height(8.dp))
        // S6b: tap-time camera QR scan next to the paste action (spec §2.1/§2.5).
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (qrCameraAvailable) {
                OutlinedButton(
                    onClick = onOpenQrScanner,
                    enabled = pairingInProgressFor == null,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.QrCode2,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.pairing_qr_scan_action))
                }
            }
            Button(
                onClick = { onAcceptPairingLink(pairingLinkInput) },
                enabled = pairingLinkInput.isNotBlank() && pairingInProgressFor == null,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.pairing_link_paste_action))
            }
        }
    }
}

@Composable
private fun CompanionSectionHeader(title: String, trailing: String?) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.weight(1f),
        )
        if (trailing != null) {
            Text(
                text = trailing,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Explicit, actionable empty state — distinct from an unchecked or failed link. */
@Composable
private fun NoPairedDesktopsCard() {
    val title = stringResource(R.string.chidori_no_desktops_paired_title)
    val body = stringResource(R.string.chidori_no_desktops_paired)
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
                .clearAndSetSemantics { contentDescription = "$title. $body" },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Outlined.Computer,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(
                    text = body,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

/** High-contrast, TalkBack-friendly summary when NSD discovery cannot start. */
@Composable
private fun DiscoveryFailedCard() {
    val title = stringResource(R.string.chidori_discovery_failed_title)
    val body = stringResource(R.string.chidori_discovery_failed)
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
                .clearAndSetSemantics {
                    contentDescription = "$title. $body"
                    liveRegion = LiveRegionMode.Polite
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.WifiOff, contentDescription = null)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(
                    text = body,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

/**
 * Calm in-progress state with an explicit manual fallback so a quiet network
 * never reads as "searching forever". Uses the same breathing dot as a
 * reconnecting link (pulse-free when animations are removed).
 */
@Composable
private fun DiscoveryProgressCard(starting: Boolean) {
    val message = stringResource(
        if (starting) R.string.chidori_discovery_starting else R.string.chidori_discovering,
    )
    val hint = stringResource(R.string.chidori_discovery_hint)
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
                .clearAndSetSemantics { contentDescription = "$message $hint" },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LinkDot(
                color = MaterialTheme.colorScheme.tertiary,
                state = CompanionLinkState.RECONNECTING,
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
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
    val summaryLabel = stringResource(companionStateLabel(summary))
    val countsLine = aggregateLine(counts, nearbyCount)
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LinkDot(
                    color = color,
                    state = summary,
                    contentDescription = summaryLabel,
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    text = summaryLabel,
                    style = MaterialTheme.typography.titleSmall,
                    color = color,
                    modifier = Modifier.weight(1f),
                )
            }
            val motionEnabled = rememberMotionEnabled()
            Crossfade(
                targetState = countsLine,
                animationSpec = if (motionEnabled) {
                    androidx.compose.animation.core.tween(220)
                } else {
                    androidx.compose.animation.core.snap()
                },
                label = "aggregateCounts",
            ) { line ->
                Text(
                    text = line,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 22.dp),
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
        if (counts.offline > 0) {
            add(pluralStringResource(R.plurals.chidori_desktops_problem, counts.offline, counts.offline))
        }
        if (counts.unchecked > 0) {
            add(pluralStringResource(R.plurals.chidori_desktops_unchecked, counts.unchecked, counts.unchecked))
        }
    }
    return parts.joinToString(" · ")
}

/**
 * One paired desktop: radio selection and quick action share the identity
 * row, while the status chip gets its own full-width line so long labels
 * ("Desktop restarted — re-pair needed") are never squeezed or clipped.
 */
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
    val selectDescription = stringResource(
        if (isActive) R.string.chidori_active_desktop_selected else R.string.chidori_select_active_desktop,
        paired.displayName,
    )
    Card(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (isActive) {
                    Modifier.border(
                        width = 1.dp,
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.4f),
                        shape = MaterialTheme.shapes.medium,
                    )
                } else {
                    Modifier
                },
            ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = 12.dp, top = 8.dp, bottom = 12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(
                    selected = isActive,
                    onClick = onSelectActive,
                    modifier = Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .semantics(mergeDescendants = false) { contentDescription = selectDescription },
                )
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = paired.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${paired.lastKnownHost}:${paired.lastKnownPort}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                when {
                    row.needsRepair -> TextButton(
                        onClick = onRepair,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.chidori_repair))
                    }
                    row.canReconnect -> TextButton(
                        onClick = onReconnect,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.chidori_reconnect))
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            LinkChip(
                text = chipText,
                color = color,
                desktopName = paired.displayName,
                state = row.state,
                hasProbe = row.hasProbe,
                detail = link?.detail,
            )
            if (!metadata.isEmpty) {
                Spacer(Modifier.height(6.dp))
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
                    row.state == CompanionLinkState.UPDATE_REQUIRED ||
                    row.state == CompanionLinkState.AUTH_LOST)
            ) {
                val detailDescription = stringResource(
                    R.string.chidori_link_detail_description,
                    paired.displayName,
                    detail,
                )
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .padding(top = 4.dp)
                        .semantics {
                            contentDescription = detailDescription
                            liveRegion = LiveRegionMode.Polite
                        },
                )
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
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Wifi,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(
                        instance.displayName,
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${instance.host}:${instance.port}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = onPairClick,
                enabled = !isPairing,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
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

/**
 * Staged pairing sheet (plan §3.3, slice S2): Contacting -> Enter code ->
 * Verifying -> Connected. TalkBack hears a polite announcement at each stage
 * change and an assertive announcement for inline code errors; the code field
 * receives focus automatically on the Enter code step and on error.
 */
@Composable
private fun PairingSheetDialog(
    sheet: PairingSheetState.Active,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    onCancel: () -> Unit,
) {
    val stage = sheet.stage
    val target = sheet.target
    val motionEnabled = rememberMotionEnabled()
    var code by remember(target.instanceId, target.host, target.port) { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }
    val stageLabel = stringResource(stage.labelRes)
    val stageDescription = stringResource(
        R.string.chidori_pairing_step_of,
        stage.stepNumber,
        PairingStage.entries.size,
        stageLabel,
    )
    val codeFieldDescription = stringResource(
        R.string.chidori_pairing_code_field_description,
        target.displayName,
    )
    val codeErrorDescription = sheet.codeError?.let { error ->
        stringResource(R.string.chidori_pairing_code_error_description, error)
    }
    val dismissible = stage == PairingStage.ENTER_CODE ||
        stage == PairingStage.CONNECTED ||
        stage == PairingStage.FAILED

    LaunchedEffect(stage) {
        if (stage == PairingStage.ENTER_CODE) {
            code = ""
            runCatching { focusRequester.requestFocus() }
        }
    }
    LaunchedEffect(sheet.codeError) {
        if (sheet.codeError != null) runCatching { focusRequester.requestFocus() }
    }

    AlertDialog(
        onDismissRequest = { if (dismissible) onDismiss() },
        properties = DialogProperties(
            dismissOnBackPress = dismissible,
            dismissOnClickOutside = false,
        ),
        icon = {
            Icon(
                imageVector = when (stage) {
                    PairingStage.CONNECTED -> Icons.Outlined.CheckCircle
                    PairingStage.FAILED -> Icons.Outlined.WifiOff
                    else -> Icons.Outlined.Computer
                },
                contentDescription = null,
                tint = when (stage) {
                    PairingStage.CONNECTED -> MaterialTheme.colorScheme.primary
                    PairingStage.FAILED -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        },
        title = {
            Column {
                Text(stringResource(R.string.chidori_pairing_sheet_title, target.displayName))
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.chidori_pairing_sheet_address, target.displayName, target.address),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        text = {
            Column {
                // One TalkBack-friendly stage description, announced politely
                // when the handshake advances (color/progress alone is not enough).
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clearAndSetSemantics {
                            contentDescription = stageDescription
                            liveRegion = LiveRegionMode.Polite
                        },
                ) {
                    LinearProgressIndicator(
                        progress = { stage.stepNumber.toFloat() / PairingStage.entries.size },
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp),
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(stageLabel, style = MaterialTheme.typography.labelLarge)
                }
                Spacer(Modifier.height(12.dp))
                androidx.compose.animation.AnimatedContent(
                    targetState = stage,
                    transitionSpec = {
                        if (motionEnabled) {
                            androidx.compose.animation.fadeIn(
                                androidx.compose.animation.core.tween(220),
                            ) togetherWith androidx.compose.animation.fadeOut(
                                androidx.compose.animation.core.tween(220),
                            )
                        } else {
                            androidx.compose.animation.fadeIn(
                                androidx.compose.animation.core.snap(),
                            ) togetherWith androidx.compose.animation.fadeOut(
                                androidx.compose.animation.core.snap(),
                            )
                        }
                    },
                    label = "pairing stage",
                ) { st ->
                    when (st) {
                    PairingStage.CONTACTING -> Text(
                        stringResource(R.string.chidori_pairing_stage_contacting_body, target.displayName),
                    )
                    PairingStage.ENTER_CODE -> {
                        Text(stringResource(R.string.chidori_pairing_code_body, target.displayName))
                        sheet.codeHint?.let { hint ->
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = stringResource(R.string.chidori_pairing_hint, hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                        OutlinedTextField(
                            value = code,
                            onValueChange = { input ->
                                val next = normalizePairingCode(input)
                                code = next
                                if (shouldAutoSubmitPairingCode(next)) onConfirm(next)
                            },
                            singleLine = true,
                            isError = sheet.codeError != null,
                            label = { Text(stringResource(R.string.chidori_pairing_code)) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(focusRequester)
                                .semantics { contentDescription = codeFieldDescription },
                        )
                        sheet.codeError?.let { error ->
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = error,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.semantics {
                                    contentDescription = codeErrorDescription ?: error
                                    liveRegion = LiveRegionMode.Assertive
                                },
                            )
                        }
                    }
                    PairingStage.VERIFYING -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.chidori_pairing_stage_verifying_body, target.displayName))
                    }
                    PairingStage.CONNECTED -> Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Outlined.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = sheet.protocolVersion?.let { version ->
                                stringResource(
                                    R.string.chidori_pairing_stage_connected_version,
                                    target.displayName,
                                    version,
                                )
                            } ?: stringResource(
                                R.string.chidori_pairing_stage_connected_body,
                                target.displayName,
                            ),
                        )
                    }
                    PairingStage.CONFIRMING_LINK -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            stringResource(
                                R.string.pairing_link_stage_confirming_body,
                                target.displayName,
                            ),
                        )
                    }
                    PairingStage.FAILED -> Text(
                        text = sheet.failureReason
                            ?: stringResource(R.string.pairing_link_failed_generic),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics {
                            liveRegion = LiveRegionMode.Assertive
                        },
                    )
                }
                }
            }
        },
        confirmButton = {
            when (stage) {
                PairingStage.ENTER_CODE -> TextButton(
                    onClick = { onConfirm(code) },
                    enabled = code.isNotBlank(),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.chidori_confirm))
                }
                PairingStage.CONNECTED -> TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(android.R.string.ok))
                }
                PairingStage.FAILED -> TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.pairing_link_failed_dismiss))
                }
                PairingStage.CONTACTING,
                PairingStage.CONFIRMING_LINK,
                PairingStage.VERIFYING -> Unit
            }
        },
        dismissButton = {
            if (stage == PairingStage.ENTER_CODE) {
                TextButton(
                    onClick = onCancel,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.cancel))
                }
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
            TextButton(
                onClick = onConfirm,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.chidori_unpair))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}
