package com.xdutsuay.chidori.screenshots

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.LifecycleRegistry
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.ide.common.rendering.api.SessionParams
import com.xdutsuay.chidori.coordinator.discovery.DiscoveryState
import com.xdutsuay.chidori.coordinator.model.AgentMode
import com.xdutsuay.chidori.coordinator.model.AgentRunDetail
import com.xdutsuay.chidori.coordinator.model.AgentRunState
import com.xdutsuay.chidori.coordinator.model.AgentRunSummary
import com.xdutsuay.chidori.coordinator.model.CoordinatorStatus
import com.xdutsuay.chidori.coordinator.model.DiscoveredInstance
import com.xdutsuay.chidori.coordinator.model.InstanceId
import com.xdutsuay.chidori.coordinator.model.PairedInstance
import com.xdutsuay.chidori.coordinator.model.PairingState
import com.xdutsuay.chidori.coordinator.model.ProtocolVersion
import com.xdutsuay.chidori.coordinator.model.RunPR
import com.xdutsuay.chidori.coordinator.ui.ChidoriScreen
import com.xdutsuay.chidori.coordinator.ui.CompanionLinkInfo
import com.xdutsuay.chidori.coordinator.ui.CompanionLinkState
import com.xdutsuay.chidori.coordinator.ui.MonitorSessionTab
import com.xdutsuay.chidori.coordinator.ui.PairingOrigin
import com.xdutsuay.chidori.coordinator.ui.PairingSheetState
import com.xdutsuay.chidori.coordinator.ui.PairingStage
import com.xdutsuay.chidori.coordinator.ui.PairingTarget
import com.xdutsuay.chidori.theme.PlaygroundTheme
import java.util.concurrent.TimeUnit
import org.junit.Rule
import org.junit.Test

/**
 * Layout evidence for the CIDE (Chidori Desktop) companion hub and desktop
 * detail: per-desktop chips, active radio, durable metadata, empty state and
 * the auth-lost detail. Excluded from `-PskipScreenshots` runs; record with
 * `recordPaparazziDebug --tests '*ChidoriScreenSnapshots*'`.
 */
class ChidoriScreenSnapshots {

    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig.PIXEL_5,
        renderingMode = SessionParams.RenderingMode.NORMAL,
        showSystemUi = false,
    )

    /** BackHandler needs an OnBackPressedDispatcherOwner; Paparazzi has none. */
    private class FakeBackPressOwner : OnBackPressedDispatcherOwner {
        override val lifecycle: LifecycleRegistry = LifecycleRegistry(this)
        override val onBackPressedDispatcher: OnBackPressedDispatcher = OnBackPressedDispatcher()
    }

    private val justNow = System.currentTimeMillis()

    private val studio = PairedInstance(
        instanceId = InstanceId("desktop-a"),
        displayName = "Studio PC",
        lastKnownHost = "192.168.1.20",
        lastKnownPort = 8027,
        pairingState = PairingState.PAIRED,
        pairedAtEpochMillis = justNow - TimeUnit.DAYS.toMillis(6),
        lastSeenAtEpochMillis = justNow - TimeUnit.MINUTES.toMillis(4),
        lastConnectedAtEpochMillis = justNow - TimeUnit.MINUTES.toMillis(4),
        lastProtocolVersion = "1.2.0",
        lastUsedAtEpochMillis = justNow - TimeUnit.DAYS.toMillis(2),
    )

    private val workshop = PairedInstance(
        instanceId = InstanceId("desktop-b"),
        displayName = "Workshop mini",
        lastKnownHost = "192.168.1.31",
        lastKnownPort = 8027,
        pairingState = PairingState.PAIRED,
        pairedAtEpochMillis = justNow - TimeUnit.DAYS.toMillis(3),
        lastSeenAtEpochMillis = justNow - TimeUnit.HOURS.toMillis(2),
        lastProtocolVersion = "1.1.0",
    )

    /** Never probed this session, so its chip must stay "not checked yet". */
    private val attic = PairedInstance(
        instanceId = InstanceId("desktop-c"),
        displayName = "Attic spare",
        lastKnownHost = "10.0.0.4",
        lastKnownPort = 8027,
        pairingState = PairingState.PAIRED,
        pairedAtEpochMillis = justNow - TimeUnit.DAYS.toMillis(20),
        lastSeenAtEpochMillis = justNow - TimeUnit.DAYS.toMillis(2),
    )

    private val nearby = DiscoveredInstance(
        instanceId = InstanceId("desktop-d"),
        displayName = "Kitchen tablet",
        host = "192.168.1.44",
        port = 8027,
        protocolVersion = ProtocolVersion("1.2.0"),
        pairingRequired = true,
    )

    private fun screen(
        paired: List<PairedInstance>,
        links: Map<String, CompanionLinkInfo>,
        activeId: String? = null,
        detail: PairedInstance? = null,
        discoveryState: DiscoveryState = DiscoveryState.ACTIVE,
        discovered: List<DiscoveredInstance> = listOf(nearby),
        monitored: PairedInstance? = null,
        monitorTabs: List<MonitorSessionTab> = emptyList(),
        monitorRuns: List<AgentRunSummary> = emptyList(),
        monitorRunDetail: AgentRunDetail? = null,
        pairingSheet: PairingSheetState = PairingSheetState.Hidden,
        pairingInProgressFor: InstanceId? = null,
        darkTheme: Boolean = true,
        nodeOfferSupported: Boolean? = null,
    ) {
        paparazzi.snapshot {
            PlaygroundTheme(isDarkTheme = darkTheme, isDynamicColor = false) {
                CompositionLocalProvider(LocalOnBackPressedDispatcherOwner provides FakeBackPressOwner()) {
                    ChidoriScreen(
                        discoveredInstances = discovered,
                        pairedInstances = paired,
                        pairingInProgressFor = pairingInProgressFor,
                        lastPairingError = null,
                        linkStates = links,
                        activeDesktopId = activeId,
                        desktopDetail = detail,
                        discoveryState = discoveryState,
                        pairingSheet = pairingSheet,
                        manualHost = "192.168.1.20",
                        manualPort = "8027",
                        monitoredInstance = monitored,
                        monitorStatus = if (monitored != null) CoordinatorStatus.RUNNING else null,
                        monitorRuns = monitorRuns,
                        monitorRunDetail = monitorRunDetail,
                        monitorSessionTabs = monitorTabs,
                        nodeOfferingForId = null,
                        nodeOfferSupported = nodeOfferSupported ?: (detail != null),
                        onManualHostChanged = {},
                        onManualPortChanged = {},
                        onBeginPairing = {},
                        onBeginManualPairing = {},
                        onConfirmPairingCode = { _, _ -> },
                        onDismissPairingSheet = {},
                        onUnpair = {},
                        onPairedInstanceClick = {},
                        onCloseMonitor = {},
                        onRunClick = {},
                        onDismissRunDetail = {},
                        onOpenChat = {},
                        onCloseChat = {},
                        onChatInputChanged = {},
                        onSendChat = {},
                        onDismissError = {},
                        onBackClick = {},
                    )
                }
            }
        }
    }

    /** Mixed chips, durable metadata and an explicit active selection. */
    @Test
    fun companionHub_mixedLinks() {
        screen(
            paired = listOf(studio, workshop, attic),
            links = mapOf(
                studio.instanceId.value to CompanionLinkInfo(
                    state = CompanionLinkState.CONNECTED,
                    lastCheckedAtEpochMillis = justNow,
                ),
                workshop.instanceId.value to CompanionLinkInfo(
                    state = CompanionLinkState.AUTH_LOST,
                    detail = "Pairing expired or revoked (HTTP 401)",
                    consecutiveFailures = 1,
                    lastCheckedAtEpochMillis = justNow,
                ),
                attic.instanceId.value to CompanionLinkInfo(
                    state = CompanionLinkState.RECONNECTING,
                    consecutiveFailures = 2,
                    lastCheckedAtEpochMillis = justNow,
                ),
            ),
            activeId = workshop.instanceId.value,
        )
    }

    /** Nothing paired and discovery failed: both empty-state hints at once. */
    @Test
    fun companionHub_emptyDiscoveryFailed() {
        screen(
            paired = emptyList(),
            links = emptyMap(),
            discoveryState = DiscoveryState.FAILED,
            discovered = emptyList(),
        )
    }

    /** Desktop detail for a revoked token: chip, metadata and every action. */
    @Test
    fun desktopDetail_authLost() {
        screen(
            paired = listOf(studio, workshop),
            links = mapOf(
                studio.instanceId.value to CompanionLinkInfo(
                    state = CompanionLinkState.CONNECTED,
                    lastCheckedAtEpochMillis = justNow,
                ),
                workshop.instanceId.value to CompanionLinkInfo(
                    state = CompanionLinkState.AUTH_LOST,
                    detail = "Pairing expired or revoked (HTTP 401)",
                    consecutiveFailures = 1,
                    lastCheckedAtEpochMillis = justNow,
                ),
            ),
            activeId = studio.instanceId.value,
            detail = workshop,
        )
    }

    /** Three open monitor sessions: chips switch desktops without leaving the monitor. */
    @Test
    fun monitor_multiSession() {
        screen(
            paired = listOf(studio, workshop, attic),
            links = emptyMap(),
            monitored = studio,
            monitorTabs = listOf(
                MonitorSessionTab(studio.instanceId.value, studio.displayName, isVisible = true),
                MonitorSessionTab(workshop.instanceId.value, workshop.displayName, isVisible = false),
                MonitorSessionTab(attic.instanceId.value, attic.displayName, isVisible = false),
            ),
            monitorRuns = listOf(
                AgentRunSummary(
                    runId = "run-1",
                    mode = AgentMode.AGENT,
                    // 0 keeps the row to its state label; an absolute start time
                    // would make the golden depend on when it was recorded.
                    startedAtEpochMillis = 0L,
                    state = AgentRunState.RUNNING,
                    currentStep = "Editing ChidoriViewModel.kt",
                ),
            ),
        )
    }

    /** Staged pairing sheet on the Enter code step: hint + inline wrong-code error. */
    @Test
    fun pairingSheet_enterCode() {
        screen(
            paired = listOf(studio),
            links = mapOf(
                studio.instanceId.value to CompanionLinkInfo(
                    state = CompanionLinkState.CONNECTED,
                    lastCheckedAtEpochMillis = justNow,
                ),
            ),
            pairingSheet = PairingSheetState.Active(
                stage = PairingStage.ENTER_CODE,
                target = PairingTarget(
                    instanceId = nearby.instanceId,
                    displayName = nearby.displayName,
                    host = nearby.host,
                    port = nearby.port,
                    origin = PairingOrigin.NEARBY,
                ),
                codeHint = "Shown on desktop, phone must ask user to confirm",
                codeError = "That code didn't match or has expired. Check the code on the desktop and try again.",
            ),
            pairingInProgressFor = nearby.instanceId,
        )
    }

    /** A PAIRING_IN_PROGRESS row left over from a dismissed sheet offers recovery. */
    @Test
    fun companionHub_unfinishedPairing() {
        val unfinished = studio.copy(pairingState = PairingState.PAIRING_IN_PROGRESS)
        screen(
            paired = listOf(unfinished),
            links = emptyMap(),
        )
    }

    /** Every status chip at once: connected, reconnecting, error, update-required, auth-lost, unchecked. */
    @Test
    fun companionHub_statusMatrix() {
        val server = studio.copy(
            instanceId = InstanceId("desktop-e"),
            displayName = "Living room server",
            lastKnownHost = "192.168.1.60",
        )
        val laptop = studio.copy(
            instanceId = InstanceId("desktop-f"),
            displayName = "Travel laptop",
            lastKnownHost = "192.168.1.77",
        )
        screen(
            paired = listOf(studio, workshop, attic, server, laptop),
            links = mapOf(
                studio.instanceId.value to CompanionLinkInfo(
                    state = CompanionLinkState.CONNECTED,
                    lastCheckedAtEpochMillis = justNow,
                ),
                workshop.instanceId.value to CompanionLinkInfo(
                    state = CompanionLinkState.AUTH_LOST,
                    detail = "Pairing expired or revoked (HTTP 401)",
                    consecutiveFailures = 1,
                    lastCheckedAtEpochMillis = justNow,
                ),
                attic.instanceId.value to CompanionLinkInfo(
                    state = CompanionLinkState.RECONNECTING,
                    consecutiveFailures = 2,
                    lastCheckedAtEpochMillis = justNow,
                ),
                server.instanceId.value to CompanionLinkInfo(
                    state = CompanionLinkState.UPDATE_REQUIRED,
                    detail = "Desktop uses protocol 2.0; this app supports 1.2.0",
                    lastCheckedAtEpochMillis = justNow,
                ),
                laptop.instanceId.value to CompanionLinkInfo(
                    state = CompanionLinkState.ERROR,
                    detail = "Connection timed out",
                    lastCheckedAtEpochMillis = justNow,
                ),
            ),
            activeId = studio.instanceId.value,
            discovered = emptyList(),
        )
    }

    /** An unchecked row (never probed this session) must not claim to be offline. */
    @Test
    fun companionHub_notCheckedYet() {
        screen(
            paired = listOf(attic),
            links = emptyMap(),
            discovered = emptyList(),
        )
    }

    /** Discovery active with no results yet: calm progress plus manual fallback. */
    @Test
    fun companionHub_discovering() {
        screen(
            paired = emptyList(),
            links = emptyMap(),
            discoveryState = DiscoveryState.ACTIVE,
            discovered = emptyList(),
        )
    }

    /** Active, connected desktop detail: selected state, disabled Use for chat, node switch. */
    @Test
    fun desktopDetail_connected() {
        screen(
            paired = listOf(studio, workshop),
            links = mapOf(
                studio.instanceId.value to CompanionLinkInfo(
                    state = CompanionLinkState.CONNECTED,
                    lastCheckedAtEpochMillis = justNow,
                ),
            ),
            activeId = studio.instanceId.value,
            detail = studio,
            nodeOfferSupported = true,
        )
    }

    /** Light theme contrast check for the mixed hub chips and error summary. */
    @Test
    fun companionHub_mixedLinksLight() {
        screen(
            paired = listOf(studio, workshop, attic),
            links = mapOf(
                studio.instanceId.value to CompanionLinkInfo(
                    state = CompanionLinkState.CONNECTED,
                    lastCheckedAtEpochMillis = justNow,
                ),
                workshop.instanceId.value to CompanionLinkInfo(
                    state = CompanionLinkState.AUTH_LOST,
                    detail = "Pairing expired or revoked (HTTP 401)",
                    consecutiveFailures = 1,
                    lastCheckedAtEpochMillis = justNow,
                ),
                attic.instanceId.value to CompanionLinkInfo(
                    state = CompanionLinkState.RECONNECTING,
                    consecutiveFailures = 2,
                    lastCheckedAtEpochMillis = justNow,
                ),
            ),
            activeId = workshop.instanceId.value,
            darkTheme = false,
        )
    }

    /** Needs-you gate detail: reason, workflow/run ids, branch and PR context before approval. */
    @Test
    fun monitor_needsYouGateDetail() {
        val gateRun = AgentRunSummary(
            runId = "companion-run-42",
            mode = AgentMode.AGENT,
            startedAtEpochMillis = 0L,
            state = AgentRunState.NEEDS_YOU,
            currentStep = "Waiting on approval gate",
            reason = "Awaiting approval before applying changes",
            branch = "feat/kma-288",
            pr = RunPR(
                state = "open",
                number = 42,
                url = "https://example.com/org/repo/pull/42",
                checksStatus = "pending",
                checksUrl = "https://example.com/org/repo/pull/42/checks",
            ),
            workflowRunId = "wf-engine-7",
        )
        screen(
            paired = listOf(studio),
            links = emptyMap(),
            monitored = studio,
            monitorRuns = listOf(gateRun),
            monitorRunDetail = AgentRunDetail(
                summary = gateRun,
                currentStep = "Waiting on approval gate",
                logTail = listOf("step: resolved context", "step: paused for user approval"),
            ),
            discovered = emptyList(),
        )
    }
}
