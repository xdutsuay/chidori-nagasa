package com.xdutsuay.chidori.coordinator.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
// animateItem is an extension on Modifier within LazyItemScope; no import needed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.xdutsuay.chidori.R
import com.xdutsuay.chidori.theme.rememberMotionEnabled
import com.xdutsuay.chidori.coordinator.model.AgentMode
import com.xdutsuay.chidori.coordinator.model.AgentRunDetail
import com.xdutsuay.chidori.coordinator.model.AgentRunState
import com.xdutsuay.chidori.coordinator.model.AgentRunSummary
import com.xdutsuay.chidori.coordinator.model.CoordinatorStatus
import com.xdutsuay.chidori.coordinator.model.PairedInstance
import com.xdutsuay.chidori.coordinator.model.RunPR
import com.xdutsuay.chidori.conversation.GenerationHaptics
import com.xdutsuay.chidori.storage.StoragePreferences
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay

/** How long an in-app "Copied …" confirmation stays visible. */
private const val COPY_CONFIRMATION_MILLIS = 2_000L

/**
 * Coordinator status + run list for one paired instance (PRD.md §6.3).
 * Read-only — protocol §2.4's v1 scope has no run-triggering or control
 * actions from the phone.
 *
 * Rendered *in place* inside the Chidori Desktop screen (see ChidoriScreen /
 * ChidoriDetailContent), not as its own nav destination — that keeps it
 * working identically on the phone Fragment/nav path and the tablet two-pane
 * detail pane (which has no NavController of its own). [showBackHeader] draws
 * an in-content back row for surfaces whose surrounding app bar can't be made
 * instance-aware (the tablet detail pane, whose TopAppBar title is owned by
 * SettingsScreen); the phone path drives back through its own TopAppBar and
 * passes false.
 *
 * Polls via [ChidoriViewModel]; see that class for why (no WS push for
 * status/runs in WIRE_CONTRACT.md v1).
 *
 * KMA-129 adds remote stop + inject on the run detail surface.
 */
@Composable
fun ChidoriMonitorContent(
    displayName: String,
    address: String? = null,
    status: CoordinatorStatus?,
    statusMessage: String? = null,
    runs: List<AgentRunSummary>,
    runningSteps: Map<String, String>,
    lastUpdatedEpochMillis: Long?,
    /** The shown runs/status predate the current reconnect; keep them but label them. */
    stale: Boolean = false,
    /** 401/403: retrying is pointless, the only action is Re-pair. */
    authLost: Boolean = false,
    selectedRunDetail: AgentRunDetail?,
    runInjectInput: String = "",
    runControlInProgress: Boolean = false,
    /** Result of the last accept-edits call, surfaced until dismissed (P0-3). */
    runEditsResult: EditsResultSummary? = null,
    nodeOffering: Boolean,
    nodeOfferSupported: Boolean,
    showBackHeader: Boolean,
    /** Open monitor sessions; more than one means the chip row is shown (M6). */
    sessionTabs: List<MonitorSessionTab> = emptyList(),
    /** Paired desktops that can still be opened (empty at the 3-session cap). */
    openableDesktops: List<PairedInstance> = emptyList(),
    onSelectSession: (String) -> Unit = {},
    onCloseSession: (String) -> Unit = {},
    onOpenSession: (PairedInstance) -> Unit = {},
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
    onOpenChatClick: () -> Unit,
    onNodeOfferingChange: (Boolean) -> Unit,
    onClose: () -> Unit,
    onReconnect: () -> Unit = {},
    onRetryNow: () -> Unit = {},
    onRepair: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val clipboard = LocalClipboardManager.current
    val motionEnabled = rememberMotionEnabled()
    var copiedLabelRes by remember { mutableStateOf<Int?>(null) }
    fun copyPayload(payload: RunCopyPayload) {
        clipboard.setText(AnnotatedString(payload.value))
        copiedLabelRes = payload.field.labelRes
    }
    LaunchedEffect(copiedLabelRes) {
        if (copiedLabelRes != null) {
            delay(COPY_CONFIRMATION_MILLIS)
            copiedLabelRes = null
        }
    }
    // Gate decisions are one step behind an explicit confirmation so a tap on
    // a run card never approves/rejects blindly (P0-3). Reset when the detail
    // changes to a different run.
    var pendingGateAction by remember(selectedRunDetail?.summary?.runId) {
        mutableStateOf<GateAction?>(null)
    }

    Column(modifier = modifier.padding(16.dp)) {
        if (sessionTabs.isNotEmpty()) {
            MonitorSessionRow(
                tabs = sessionTabs,
                openable = openableDesktops,
                onSelect = onSelectSession,
                onClose = onCloseSession,
                onOpen = onOpenSession,
            )
            Spacer(Modifier.height(8.dp))
        }
        if (showBackHeader) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.back),
                    )
                }
                Spacer(Modifier.width(4.dp))
                Text(
                    displayName,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onOpenChatClick) {
                    Text(stringResource(R.string.chidori_chat_action))
                }
            }
            Spacer(Modifier.height(12.dp))
        }
        if (authLost) {
            MonitorAuthLostBanner(displayName = displayName, onRepair = onRepair)
            Spacer(Modifier.height(8.dp))
        } else if (status == CoordinatorStatus.DISCONNECTED) {
            MonitorDisconnectBanner(
                displayName = displayName,
                detailMessage = statusMessage,
                onReconnect = onReconnect,
            )
            Spacer(Modifier.height(8.dp))
        }
        StatusCard(
            address = address,
            status = status,
            statusMessage = statusMessage,
            lastUpdatedEpochMillis = lastUpdatedEpochMillis,
            stale = stale,
            onRetryNow = onRetryNow,
        )
        Spacer(Modifier.height(8.dp))
        // CP5: always show Local vs Node so the paired surface never looks ambiguous.
        Text(
            text = when {
                nodeOffering -> stringResource(R.string.chidori_mode_node)
                nodeOfferSupported -> stringResource(R.string.chidori_mode_node_ready)
                else -> stringResource(R.string.chidori_mode_local)
            },
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.height(8.dp))
        if (nodeOfferSupported) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.chidori_node_offer_title),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            text = stringResource(R.string.chidori_node_offer_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    androidx.compose.material3.Switch(
                        checked = nodeOffering,
                        onCheckedChange = onNodeOfferingChange,
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
        }
        runEditsResult?.let { result ->
            RunEditsResultBanner(result = result, onDismiss = onDismissRunEditsResult)
            Spacer(Modifier.height(8.dp))
        }
        copiedLabelRes?.let { labelRes ->
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = stringResource(R.string.chidori_run_copied, stringResource(labelRes)),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            Spacer(Modifier.height(8.dp))
        }
        Text(
            text = stringResource(R.string.chidori_runs_section),
            style = MaterialTheme.typography.titleMedium,
        )
        Spacer(Modifier.height(8.dp))
        if (runs.isEmpty()) {
            Text(
                text = stringResource(R.string.chidori_watching_runs, displayName),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth()) {
                items(runs, key = { it.runId }) { run ->
                    RunRow(
                        run = run,
                        currentStep = runningSteps[run.runId] ?: run.currentStep,
                        onClick = { onRunClick(run) },
                        onCopyPayload = ::copyPayload,
                        modifier = Modifier,
                    )
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }

    selectedRunDetail?.let { detail ->
        RunDetailDialog(
            detail = detail,
            injectInput = runInjectInput,
            controlInProgress = runControlInProgress,
            onInjectInputChanged = onRunInjectInputChanged,
            onStop = onStopRun,
            onInject = onInjectRunMessage,
            onGateAction = { pendingGateAction = it },
            onCopyPayload = ::copyPayload,
            onDismiss = onDismissRunDetail,
        )
    }
    pendingGateAction?.let { action ->
        selectedRunDetail?.let { detail ->
            GateActionConfirmDialog(
                action = action,
                displayName = displayName,
                detail = detail,
                controlInProgress = runControlInProgress,
                onConfirm = {
                    pendingGateAction = null
                    // Dispatch before dismissing: dismissRunDetail clears
                    // session.detailRunId, which the ViewModel needs to route
                    // the approved/rejected action.
                    when (action) {
                        GateAction.APPROVE_GATE -> onApproveRunGate()
                        GateAction.REJECT_GATE -> onRejectRunGate()
                        GateAction.ACCEPT_EDITS -> onAcceptRunEdits()
                        GateAction.REJECT_EDITS -> onRejectRunEdits()
                    }
                    onDismissRunDetail()
                },
                onDismiss = { pendingGateAction = null },
            )
        }
    }
}

@Composable
private fun MonitorSessionRow(
    tabs: List<MonitorSessionTab>,
    openable: List<PairedInstance>,
    onSelect: (String) -> Unit,
    onClose: (String) -> Unit,
    onOpen: (PairedInstance) -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
    ) {
        tabs.forEach { tab ->
            FilterChip(
                selected = tab.isVisible,
                onClick = { onSelect(tab.instanceId) },
                modifier = Modifier.heightIn(min = 48.dp),
                label = {
                    Text(
                        text = tab.displayName,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                trailingIcon = {
                    IconButton(
                        onClick = { onClose(tab.instanceId) },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(
                                R.string.chidori_monitor_close_session,
                                tab.displayName,
                            ),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                },
            )
        }
        if (openable.isNotEmpty()) {
            Box {
                AssistChip(
                    onClick = { menuOpen = true },
                    modifier = Modifier.heightIn(min = 48.dp),
                    label = { Text(stringResource(R.string.chidori_monitor_open_session)) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.Add,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                )
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    openable.forEach { desktop ->
                        DropdownMenuItem(
                            text = { Text(desktop.displayName) },
                            onClick = {
                                menuOpen = false
                                onOpen(desktop)
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusCard(
    address: String?,
    status: CoordinatorStatus?,
    statusMessage: String?,
    lastUpdatedEpochMillis: Long?,
    stale: Boolean,
    onRetryNow: () -> Unit,
) {
    val timeFormat = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
    val statusLabel = when (status) {
        null -> stringResource(R.string.chidori_status_loading)
        CoordinatorStatus.IDLE -> stringResource(R.string.chidori_status_idle)
        CoordinatorStatus.RUNNING -> stringResource(R.string.chidori_status_running)
        CoordinatorStatus.ERROR -> stringResource(R.string.chidori_status_error)
        CoordinatorStatus.DISCONNECTED -> stringResource(R.string.chidori_status_disconnected)
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (status == null) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .height(16.dp)
                        .width(16.dp)
                        .semantics { contentDescription = statusLabel },
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary,
                )
            } else {
                val color = when (status) {
                    CoordinatorStatus.IDLE -> MaterialTheme.colorScheme.onSurfaceVariant
                    CoordinatorStatus.RUNNING -> MaterialTheme.colorScheme.primary
                    CoordinatorStatus.ERROR -> MaterialTheme.colorScheme.error
                    CoordinatorStatus.DISCONNECTED -> MaterialTheme.colorScheme.error
                }
                DotIndicator(color = color, contentDescription = statusLabel)
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.titleSmall,
                )
                if (!address.isNullOrBlank()) {
                    Text(
                        text = address,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (!statusMessage.isNullOrBlank() && status != CoordinatorStatus.DISCONNECTED) {
                    Text(
                        text = statusMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                if (lastUpdatedEpochMillis != null &&
                    (status != CoordinatorStatus.DISCONNECTED || stale)
                ) {
                    Text(
                        text = stringResource(
                            R.string.chidori_monitor_updated,
                            timeFormat.format(Date(lastUpdatedEpochMillis)),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (stale) {
                    // Keep the last known board on screen but never let it look
                    // live: an explicit stale label next to a Retry now action.
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = stringResource(R.string.chidori_monitor_stale),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = onRetryNow,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.chidori_retry_now))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MonitorAuthLostBanner(displayName: String, onRepair: () -> Unit) {
    val title = stringResource(R.string.chidori_monitor_auth_lost_banner, displayName)
    val detail = stringResource(R.string.chidori_monitor_auth_lost_detail)
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.Lock, contentDescription = null)
            Spacer(Modifier.width(12.dp))
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clearAndSetSemantics {
                        contentDescription = "$title. $detail"
                        liveRegion = LiveRegionMode.Polite
                    },
            ) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            TextButton(
                onClick = onRepair,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                ),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.chidori_repair))
            }
        }
    }
}

@Composable
private fun DotIndicator(color: Color, contentDescription: String) {
    Box(
        modifier = Modifier
            .height(12.dp)
            .width(12.dp)
            .clip(CircleShape)
            .background(color)
            .semantics { this.contentDescription = contentDescription },
    )
}

@Composable
private fun MonitorDisconnectBanner(displayName: String, detailMessage: String?, onReconnect: () -> Unit) {
    val title = stringResource(R.string.chidori_monitor_disconnected_banner, displayName)
    val summary = if (detailMessage.isNullOrBlank()) {
        title
    } else {
        stringResource(R.string.chidori_link_detail_description, title, detailMessage)
    }
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.WifiOff, contentDescription = null)
            Spacer(Modifier.width(12.dp))
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clearAndSetSemantics {
                        contentDescription = summary
                        liveRegion = LiveRegionMode.Polite
                    },
            ) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                if (!detailMessage.isNullOrBlank()) {
                    Text(
                        text = detailMessage,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
            TextButton(
                onClick = onReconnect,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                ),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.chidori_reconnect))
            }
        }
    }
}

@Composable
private fun RunRow(
    run: AgentRunSummary,
    currentStep: String?,
    onClick: () -> Unit,
    onCopyPayload: (RunCopyPayload) -> Unit,
    modifier: Modifier = Modifier,
) {
    val timeFormat = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
    val isRunning = run.state == AgentRunState.RUNNING
    val needsYou = run.state == AgentRunState.NEEDS_YOU
    val cardColors = when {
        needsYou -> CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)
        isRunning -> CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
        else -> CardDefaults.cardColors()
    }
    val borderColor = when {
        needsYou -> MaterialTheme.colorScheme.tertiary
        isRunning -> MaterialTheme.colorScheme.primary
        else -> null
    }
    Card(
        onClick = onClick,
        colors = cardColors,
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (borderColor != null) {
                    Modifier.border(
                        width = 1.dp,
                        color = borderColor,
                        shape = CardDefaults.shape,
                    )
                } else {
                    Modifier
                },
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = when (run.mode) {
                        AgentMode.ASK -> stringResource(R.string.chidori_mode_ask)
                        AgentMode.AGENT -> stringResource(R.string.chidori_mode_agent)
                        AgentMode.PLAN -> stringResource(R.string.chidori_mode_plan)
                        AgentMode.DEBUG -> stringResource(R.string.chidori_mode_debug)
                    },
                    style = MaterialTheme.typography.bodyLarge,
                )
                val stateLabel = when (run.state) {
                    AgentRunState.RUNNING -> stringResource(R.string.chidori_run_running)
                    AgentRunState.COMPLETED -> stringResource(R.string.chidori_run_completed)
                    AgentRunState.FAILED -> stringResource(R.string.chidori_run_failed)
                    AgentRunState.NEEDS_YOU -> stringResource(R.string.chidori_run_needs_you)
                }
                val started = if (run.startedAtEpochMillis > 0L) {
                    timeFormat.format(Date(run.startedAtEpochMillis))
                } else {
                    null
                }
                Text(
                    text = if (started != null) "$stateLabel · $started" else stateLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!run.reason.isNullOrBlank()) {
                    Text(
                        text = run.reason,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                if (!currentStep.isNullOrBlank()) {
                    Text(
                        text = currentStep,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (needsYou) {
                            MaterialTheme.colorScheme.onTertiaryContainer
                        } else {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        },
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                run.pr?.let { pr ->
                    Text(
                        text = formatRunPrLabel(pr),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
            RunCopyMenu(summary = run, onCopy = onCopyPayload)
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Overflow menu for copying identifiers that are actually present on the wire. */
@Composable
private fun RunCopyMenu(
    summary: AgentRunSummary,
    onCopy: (RunCopyPayload) -> Unit,
) {
    val payloads = runCopyPayloads(summary)
    if (payloads.isEmpty()) return
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(
            onClick = { expanded = true },
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.MoreVert,
                contentDescription = stringResource(R.string.chidori_run_copy),
                modifier = Modifier.size(20.dp),
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            payloads.forEach { payload ->
                DropdownMenuItem(
                    text = { Text(stringResource(payload.field.labelRes)) },
                    onClick = {
                        expanded = false
                        onCopy(payload)
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
    }
}

@Composable
private fun RunEditsResultBanner(
    result: EditsResultSummary,
    onDismiss: () -> Unit,
) {
    val parts = buildList {
        if (result.appliedCount > 0) {
            add(pluralStringResource(R.plurals.chidori_run_edits_applied, result.appliedCount, result.appliedCount))
        }
        if (result.failedCount > 0) {
            add(pluralStringResource(R.plurals.chidori_run_edits_failed, result.failedCount, result.failedCount))
        }
    }
    val headline = if (parts.isEmpty()) {
        stringResource(R.string.chidori_run_edits_result_empty)
    } else {
        parts.joinToString(" \u00B7 ")
    }
    val failedDetail = result.failed.take(3).joinToString(", ").takeIf { it.isNotEmpty() }
    val isError = result.failedCount > 0
    Surface(
        color = if (isError) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.tertiaryContainer
        },
        contentColor = if (isError) {
            MaterialTheme.colorScheme.onErrorContainer
        } else {
            MaterialTheme.colorScheme.onTertiaryContainer
        },
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            ) {
                Text(headline, style = MaterialTheme.typography.titleSmall)
                if (failedDetail != null) {
                    Text(
                        text = stringResource(R.string.chidori_run_edits_failed_paths, failedDetail),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
            IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = stringResource(R.string.close),
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun formatRunPrLabel(pr: RunPR): String {
    val parts = runPrLabelParts(pr)
    val checksPart = parts.checksStatus?.let { " \u00B7 $it" }.orEmpty()
    return if (parts.number != null) {
        stringResource(R.string.chidori_run_pr_numbered, parts.number, parts.state) + checksPart
    } else {
        stringResource(R.string.chidori_run_pr_state, parts.state) + checksPart
    }
}

@Composable
private fun RunDetailDialog(
    detail: AgentRunDetail,
    injectInput: String,
    controlInProgress: Boolean,
    onInjectInputChanged: (String) -> Unit,
    onStop: () -> Unit,
    onInject: () -> Unit,
    onGateAction: (GateAction) -> Unit,
    onCopyPayload: (RunCopyPayload) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val isRunning = detail.summary.state == AgentRunState.RUNNING
    val needsYou = detail.summary.state == AgentRunState.NEEDS_YOU
    val contextLines = remember(detail) { gateContextLines(detail) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.chidori_run_detail_title),
                    modifier = Modifier.weight(1f),
                )
                RunCopyMenu(summary = detail.summary, onCopy = onCopyPayload)
            }
        },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                if (needsYou) {
                    Text(
                        text = stringResource(R.string.chidori_run_needs_you),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                    Text(
                        text = stringResource(R.string.chidori_run_gate_context_title),
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    contextLines.forEach { line ->
                        Text(
                            text = stringResource(
                                R.string.chidori_run_gate_context_line,
                                stringResource(line.label.labelRes),
                                line.value,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = stringResource(R.string.chidori_run_gate_actions),
                        style = MaterialTheme.typography.labelMedium,
                    )
                    Row(modifier = Modifier.padding(top = 4.dp)) {
                        TextButton(
                            onClick = {
                                if (StoragePreferences(context).hapticOnGeneration &&
                                    GenerationHaptics.isSystemHapticsEnabled(context)
                                ) GenerationHaptics.tick(context)
                                onGateAction(GateAction.APPROVE_GATE)
                            },
                            enabled = !controlInProgress,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.chidori_run_approve))
                        }
                        TextButton(
                            onClick = {
                                if (StoragePreferences(context).hapticOnGeneration &&
                                    GenerationHaptics.isSystemHapticsEnabled(context)
                                ) GenerationHaptics.tick(context)
                                onGateAction(GateAction.REJECT_GATE)
                            },
                            enabled = !controlInProgress,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.chidori_run_reject))
                        }
                    }
                    Text(
                        text = stringResource(R.string.chidori_run_edits_actions),
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    Text(
                        text = stringResource(R.string.chidori_run_edits_unavailable),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    Row(modifier = Modifier.padding(top = 4.dp, bottom = 8.dp)) {
                        TextButton(
                            onClick = {
                                if (StoragePreferences(context).hapticOnGeneration &&
                                    GenerationHaptics.isSystemHapticsEnabled(context)
                                ) GenerationHaptics.tick(context)
                                onGateAction(GateAction.ACCEPT_EDITS)
                            },
                            enabled = !controlInProgress,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.chidori_run_accept_edits))
                        }
                        TextButton(
                            onClick = {
                                if (StoragePreferences(context).hapticOnGeneration &&
                                    GenerationHaptics.isSystemHapticsEnabled(context)
                                ) GenerationHaptics.tick(context)
                                onGateAction(GateAction.REJECT_EDITS)
                            },
                            enabled = !controlInProgress,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.chidori_run_reject_edits))
                        }
                    }
                }
                Text(
                    text = stringResource(R.string.chidori_run_log_tail),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
                if (detail.logTail.isEmpty()) {
                    Text(stringResource(R.string.chidori_no_log))
                } else {
                    detail.logTail.forEach { line ->
                        Text(line, style = MaterialTheme.typography.bodySmall)
                    }
                }
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = injectInput,
                    onValueChange = onInjectInputChanged,
                    enabled = !controlInProgress,
                    label = { Text(stringResource(R.string.chidori_run_inject_hint)) },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = onInject,
                enabled = !controlInProgress && injectInput.isNotBlank(),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.chidori_run_inject_send))
            }
        },
        dismissButton = {
            Row {
                if (isRunning) {
                    TextButton(
                        onClick = onStop,
                        enabled = !controlInProgress,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.chidori_run_stop))
                    }
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(android.R.string.ok))
                }
            }
        },
    )
}

/** Explicit confirmation before any gate decision reaches the desktop. */
@Composable
private fun GateActionConfirmDialog(
    action: GateAction,
    displayName: String,
    detail: AgentRunDetail,
    controlInProgress: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val contextLines = remember(detail) { gateContextLines(detail) }
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            dismissOnBackPress = !controlInProgress,
            dismissOnClickOutside = !controlInProgress,
        ),
        title = { Text(stringResource(action.titleRes)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    text = stringResource(action.bodyRes, displayName),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = stringResource(R.string.chidori_run_gate_context_title),
                    style = MaterialTheme.typography.labelMedium,
                )
                contextLines.forEach { line ->
                    Text(
                        text = stringResource(
                            R.string.chidori_run_gate_context_line,
                            stringResource(line.label.labelRes),
                            line.value,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                if (action == GateAction.ACCEPT_EDITS || action == GateAction.REJECT_EDITS) {
                    Text(
                        text = stringResource(R.string.chidori_run_edits_unavailable),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                enabled = !controlInProgress,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(action.confirmRes))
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
