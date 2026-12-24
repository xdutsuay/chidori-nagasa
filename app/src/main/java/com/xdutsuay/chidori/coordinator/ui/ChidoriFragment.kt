package com.xdutsuay.chidori.coordinator.ui

import android.content.pm.PackageManager
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.ComposeView
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.fragment.findNavController
import com.xdutsuay.chidori.coordinator.model.InstanceId
import com.xdutsuay.chidori.theme.PlaygroundTheme

/**
 * Settings -> Chidori Desktop destination (nav_chidori). See
 * ChidoriViewModel and coordinator/README.md for scope/status — v1
 * client-mode pairing UI only.
 */
class ChidoriFragment : Fragment() {

    private val viewModel: ChidoriViewModel by viewModels()

    override fun onResume() {
        super.onResume()
        // Foreground-only reconnect: resume polling and resync immediately.
        viewModel.onForeground()
        // Notification tap while already on this screen (or after Nav lands
        // here) — re-check the process-wide pending deep link.
        viewModel.consumeNeedsYouPending()
    }

    override fun onPause() {
        // Stop polling/streaming while the surface isn't visible; state is
        // kept so onResume can resync without a full reload.
        viewModel.onBackground()
        super.onPause()
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = ComposeView(inflater.context).apply {
        layoutParams = LayoutParams(MATCH_PARENT, MATCH_PARENT)
        setContent {
            PlaygroundTheme {
                // Link probing only matters while this surface is composed;
                // stop it when the Fragment's view goes away.
                DisposableEffect(Unit) {
                    viewModel.setCompanionLinksVisible(true)
                    onDispose { viewModel.setCompanionLinksVisible(false) }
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
                val nodeOfferError by viewModel.nodeOfferError.collectAsStateWithLifecycle()
                val nodeOfferSupported by viewModel.nodeOfferSupported.collectAsStateWithLifecycle()
                val qrScannerVisible by viewModel.qrScannerVisible.collectAsStateWithLifecycle()
                val qrCameraAvailable = remember {
                    requireContext().packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
                }

                ChidoriScreen(
                    discoveredInstances = discovered,
                    pairedInstances = paired,
                    pairingInProgressFor = pairingInProgressFor,
                    lastPairingError = lastPairingError,
                    linkStates = linkStates,
                    activeDesktopId = activeDesktop?.instanceId?.value,
                    desktopDetail = desktopDetail,
                    discoveryState = discoveryState,
                    pairingSheet = pairingSheet,
                    pairingSuccessMessage = pairingSuccessMessage,
                    unpairConfirmFor = unpairConfirmFor,
                    manualHost = manualHost,
                    manualPort = manualPort,
                    pairingLinkInput = pairingLinkInput,
                    pairingLinkError = pairingLinkError,
                    pendingReplaceLinkName = pendingReplaceLinkName,
                    monitoredInstance = monitoredInstance,
                    monitorStatus = monitorStatus,
                    monitorStatusMessage = monitorStatusMessage,
                    monitorRuns = monitorRuns,
                    monitorRunningSteps = monitorRunningSteps,
                    monitorLastUpdatedEpochMillis = monitorLastUpdatedEpochMillis,
                    monitorStale = monitorStale,
                    monitorAuthLost = monitorAuthLost,
                    monitorRunDetail = monitorRunDetail,
                    monitorSessionTabs = monitorTabs,
                    runInjectInput = runInjectInput,
                    runControlInProgress = runControlInProgress,
                    runEditsResult = runEditsResult,
                    chatUi = chatUi,
                    onManualHostChanged = viewModel::onManualHostChanged,
                    onManualPortChanged = viewModel::onManualPortChanged,
                    onPairingLinkInputChanged = viewModel::onPairingLinkInputChanged,
                    onAcceptPairingLink = viewModel::acceptPairingLink,
                    onConfirmReplaceLink = viewModel::confirmReplacePairingLink,
                    onDismissReplaceLink = viewModel::dismissReplacePairingLink,
                    onBeginPairing = viewModel::beginPairing,
                    onBeginManualPairing = viewModel::beginManualPairing,
                    onConfirmPairingCode = viewModel::confirmPairingCode,
                    onDismissPairingSheet = viewModel::dismissPairingSheet,
                    onCancelPairing = viewModel::cancelPairing,
                    onResumePairing = viewModel::resumePairing,
                    onDismissPairingSuccess = viewModel::dismissPairingSuccess,
                    onUnpair = viewModel::requestUnpair,
                    onDismissUnpairConfirm = viewModel::dismissUnpairConfirm,
                    onConfirmUnpair = viewModel::confirmUnpair,
                    onReconnectLink = viewModel::reconnectLink,
                    onRepairLink = viewModel::repairPairing,
                    onPairedInstanceClick = viewModel::openDesktopDetail,
                    onDesktopDetailClose = viewModel::closeDesktopDetail,
                    onSetActiveDesktop = viewModel::setActiveDesktop,
                    onMonitorDesktop = viewModel::openMonitor,
                    onChatDesktop = viewModel::openChatForDesktop,
                    onSelectMonitorSession = viewModel::selectMonitorSession,
                    onCloseMonitorSession = { id -> viewModel.closeMonitorSession(InstanceId(id)) },
                    onCloseMonitor = viewModel::closeMonitor,
                    onReconnectMonitor = viewModel::reconnectMonitor,
                    onRetryChat = viewModel::retryChatNow,
                    onRepairMonitored = viewModel::repairMonitoredPairing,
                    onRunClick = { viewModel.openRunDetail(it.runId) },
                    onDismissRunDetail = viewModel::dismissRunDetail,
                    onRunInjectInputChanged = viewModel::onRunInjectInputChanged,
                    onStopRun = viewModel::stopRun,
                    onInjectRunMessage = viewModel::injectRunMessage,
                    onApproveRunGate = viewModel::approveRunGate,
                    onRejectRunGate = viewModel::rejectRunGate,
                    onAcceptRunEdits = viewModel::acceptRunEdits,
                    onRejectRunEdits = viewModel::rejectRunEdits,
                    onDismissRunEditsResult = viewModel::dismissRunEditsResult,
                    onOpenChat = viewModel::openChat,
                    onCloseChat = viewModel::closeChat,
                    onChatInputChanged = viewModel::onChatInputChanged,
                    onSendChat = viewModel::sendChatMessage,
                    nodeOfferingForId = nodeOfferingFor?.value,
                    nodeOfferSupported = nodeOfferSupported,
                    onNodeOfferingChange = viewModel::setNodeOffering,
                    onNodeOfferingForDesktop = { instance, enabled ->
                        viewModel.setNodeOfferingFor(instance.instanceId, enabled)
                    },
                    nodeOfferError = nodeOfferError,
                    onDismissNodeOfferError = viewModel::dismissNodeOfferError,
                    onDismissError = viewModel::dismissError,
                    onBackClick = { findNavController().popBackStack() },
                    qrScannerVisible = qrScannerVisible,
                    qrCameraAvailable = qrCameraAvailable,
                    onOpenQrScanner = viewModel::openQrScanner,
                    onCloseQrScanner = viewModel::closeQrScanner,
                    onAcceptScannedPairingPayload = viewModel::acceptScannedPairingPayload,
                )
            }
        }
    }
}
