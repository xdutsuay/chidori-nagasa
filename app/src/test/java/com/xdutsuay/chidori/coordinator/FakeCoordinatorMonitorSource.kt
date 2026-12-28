package com.xdutsuay.chidori.coordinator

import com.xdutsuay.chidori.coordinator.model.AgentMode
import com.xdutsuay.chidori.coordinator.model.AgentRunDetail
import com.xdutsuay.chidori.coordinator.model.AgentRunState
import com.xdutsuay.chidori.coordinator.model.AgentRunSummary
import com.xdutsuay.chidori.coordinator.model.CoordinatorStatus
import com.xdutsuay.chidori.coordinator.model.CoordinatorStatusInfo
import com.xdutsuay.chidori.coordinator.model.InstanceId
import com.xdutsuay.chidori.coordinator.model.NotificationsPage
import com.xdutsuay.chidori.coordinator.model.PairedInstance
import com.xdutsuay.chidori.coordinator.model.PairingState
import com.xdutsuay.chidori.coordinator.transport.CoordinatorHttpException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/** Deterministic fake for process-wide driver / badge / inbox ownership tests. */
internal class FakeCoordinatorMonitorSource(
    paired: List<PairedInstance> = emptyList(),
) : CoordinatorMonitorSource {

    val pairedFlow = MutableStateFlow(paired)

    val statusCalls = AtomicInteger()
    val listRunsCalls = AtomicInteger()
    val pollNotificationsCalls = AtomicInteger()
    val getRunDetailCalls = AtomicInteger()
    val recordConnectedCalls = AtomicInteger()
    val markRequiresRepairCalls = AtomicInteger()

    val statusByInstance = mutableMapOf<String, Int>()
    val listRunsByInstanceId = mutableMapOf<String, Int>()
    val notificationsByInstanceId = mutableMapOf<String, MutableList<Pair<Long, Long>>>()

    private fun bump(map: MutableMap<String, Int>, id: String) {
        map[id] = (map[id] ?: 0) + 1
    }

    val listRunsByInstance = mutableMapOf<String, MutableList<List<AgentRunSummary>>>()
    val notificationsByInstance = mutableMapOf<String, MutableList<NotificationsPage>>()
    private val queuedPageCalls = mutableMapOf<String, Int>()

    /** Optional hook invoked before returning each `listRuns` (to simulate in-flight work). */
    var onListRuns: (suspend (InstanceId) -> Unit)? = null
    var onPollNotifications: (suspend (InstanceId, Long, Long) -> Unit)? = null

    var statusFailsFor: Set<String> = emptySet()
    var runsFailsFor: Set<String> = emptySet()
    var notificationsAuthLostFor: Set<String> = emptySet()

    override fun observePairedInstances(): Flow<List<PairedInstance>> = pairedFlow

    override suspend fun getStatus(instanceId: InstanceId): CoordinatorStatusInfo {
        delay(1L)
        statusCalls.incrementAndGet()
        bump(statusByInstance, instanceId.value)
        if (instanceId.value in statusFailsFor) throw IOException("status offline")
        return CoordinatorStatusInfo(CoordinatorStatus.IDLE)
    }

    override suspend fun listRuns(instanceId: InstanceId): List<AgentRunSummary> {
        delay(1L)
        listRunsCalls.incrementAndGet()
        bump(listRunsByInstanceId, instanceId.value)
        onListRuns?.invoke(instanceId)
        if (instanceId.value in runsFailsFor) throw IOException("runs offline")
        return listRunsByInstance[instanceId.value]?.firstOrNull() ?: emptyList()
    }

    override suspend fun pollNotifications(
        instanceId: InstanceId,
        since: Long,
        waitMs: Long,
    ): NotificationsPage {
        val queued = notificationsByInstance[instanceId.value]
        pollNotificationsCalls.incrementAndGet()
        notificationsByInstanceId.getOrPut(instanceId.value) { mutableListOf() } += (since to waitMs)
        // A 401 returns immediately (no long-poll hold), like the real endpoint.
        // Otherwise a queued page takes one `tick()` (20 ms) so each virtual
        // tick delivers at most one event page, and an empty page holds for
        // wait_ms like the real long-poll.
        if (instanceId.value in notificationsAuthLostFor) {
            delay(1L)
            throw CoordinatorHttpException(401, "GET /notifications → HTTP 401")
        }
        val pageIndex = queuedPageCalls[instanceId.value] ?: 0
        // First queued page completes within one tick (10 ms); subsequent pages
        // take longer so a single test tick never drains the whole event log.
        delay(if (!queued.isNullOrEmpty()) if (pageIndex == 0) 10L else 40L else waitMs.coerceAtLeast(1L))
        onPollNotifications?.invoke(instanceId, since, waitMs)
        return if (!queued.isNullOrEmpty()) {
            queuedPageCalls[instanceId.value] = pageIndex + 1
            queued.removeAt(0)
        } else {
            NotificationsPage(events = emptyList(), cursor = since)
        }
    }

    override suspend fun getRunDetail(instanceId: InstanceId, runId: String): AgentRunDetail {
        getRunDetailCalls.incrementAndGet()
        return AgentRunDetail(
            summary = AgentRunSummary(runId, AgentMode.ASK, 0L, AgentRunState.COMPLETED),
            currentStep = null,
            logTail = emptyList(),
        )
    }

    override suspend fun recordDesktopConnected(instanceId: InstanceId, protocolVersion: String?) {
        recordConnectedCalls.incrementAndGet()
    }

    override suspend fun markDesktopRequiresRepair(instanceId: InstanceId) {
        markRequiresRepairCalls.incrementAndGet()
    }

    companion object {
        fun desktop(
            id: String,
            name: String = id,
            state: PairingState = PairingState.PAIRED,
        ): PairedInstance = PairedInstance(
            instanceId = InstanceId(id),
            displayName = name,
            lastKnownHost = "192.168.1.10",
            lastKnownPort = 8027,
            pairingState = state,
        )

        fun run(
            runId: String,
            state: AgentRunState = AgentRunState.NEEDS_YOU,
        ): AgentRunSummary = AgentRunSummary(
            runId = runId,
            mode = AgentMode.ASK,
            startedAtEpochMillis = 0L,
            state = state,
        )
    }
}
