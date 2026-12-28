package com.xdutsuay.chidori.coordinator

import com.xdutsuay.chidori.coordinator.model.AgentRunDetail
import com.xdutsuay.chidori.coordinator.model.AgentRunSummary
import com.xdutsuay.chidori.coordinator.model.CoordinatorStatusInfo
import com.xdutsuay.chidori.coordinator.model.InstanceId
import com.xdutsuay.chidori.coordinator.model.NotificationsPage
import com.xdutsuay.chidori.coordinator.model.PairedInstance
import kotlinx.coroutines.flow.Flow

/**
 * Narrow read surface used by the process-wide companion driver and needs-you
 * pollers (MULTI-DESKTOP-COMPANION-PLAN §3.3/§4.2). Implemented by
 * [CoordinatorRepository] so callers stay behind the `net/coordinator` boundary
 * (protocol §3.4) and can be driven by a fake in JVM unit tests.
 */
interface CoordinatorMonitorSource {
    fun observePairedInstances(): Flow<List<PairedInstance>>

    suspend fun getStatus(instanceId: InstanceId): CoordinatorStatusInfo

    suspend fun listRuns(instanceId: InstanceId): List<AgentRunSummary>

    suspend fun pollNotifications(instanceId: InstanceId, since: Long, waitMs: Long): NotificationsPage

    suspend fun getRunDetail(instanceId: InstanceId, runId: String): AgentRunDetail

    suspend fun recordDesktopConnected(instanceId: InstanceId, protocolVersion: String?)

    /** Marks a desktop as needing re-pairing after a 401/403 (protocol §2.2). */
    suspend fun markDesktopRequiresRepair(instanceId: InstanceId)
}
