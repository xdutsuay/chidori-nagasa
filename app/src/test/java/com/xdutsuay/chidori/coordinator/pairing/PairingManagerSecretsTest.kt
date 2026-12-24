package com.xdutsuay.chidori.coordinator.pairing

import com.xdutsuay.chidori.coordinator.model.AgentRunDetail
import com.xdutsuay.chidori.coordinator.model.AgentRunSummary
import com.xdutsuay.chidori.coordinator.model.ApplyEditsRequest
import com.xdutsuay.chidori.coordinator.model.ApplyEditsResult
import com.xdutsuay.chidori.coordinator.model.CoordinatorConnectionState
import com.xdutsuay.chidori.coordinator.model.CoordinatorStatusInfo
import com.xdutsuay.chidori.coordinator.model.DiscoveredInstance
import com.xdutsuay.chidori.coordinator.model.InstanceId
import com.xdutsuay.chidori.coordinator.model.NotificationsPage
import com.xdutsuay.chidori.coordinator.model.PairedInstance
import com.xdutsuay.chidori.coordinator.model.PairingState
import com.xdutsuay.chidori.coordinator.model.ProtocolOffer
import com.xdutsuay.chidori.coordinator.model.ProtocolVersion
import com.xdutsuay.chidori.coordinator.model.RemoteChatMessage
import com.xdutsuay.chidori.coordinator.transport.CoordinatorApi
import com.xdutsuay.chidori.coordinator.transport.NodeRegisterPayload
import com.xdutsuay.chidori.coordinator.transport.PairingConfirmResult
import com.xdutsuay.chidori.coordinator.transport.PairingConfirmation
import com.xdutsuay.chidori.coordinator.transport.PairingOutcome
import com.xdutsuay.chidori.secrets.FakeSecretStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Token-at-rest behavior of the pairing manager: the bearer token goes to
 * [com.xdutsuay.chidori.secrets.SecretStore] (Keystore-backed on Android), Room
 * keeps only metadata, and a missing/unreadable token downgrades the record to
 * REQUIRES_REPAIR instead of crashing or endlessly retrying.
 */
class PairingManagerSecretsTest {

    private val id = InstanceId("srv-1")
    private val placeholder = InstanceId("manual:10.0.0.9:8027")

    private val store = FakePairedInstanceStore()
    private val secrets = FakeSecretStore()
    private val api = FakePairingApi()
    private val manager = PairingManagerImpl(store, api, secrets)

    private fun record(
        instanceId: InstanceId = id,
        state: PairingState = PairingState.PAIRED,
    ) = PairedInstance(
        instanceId = instanceId,
        displayName = "Desk",
        lastKnownHost = "10.0.0.5",
        lastKnownPort = 8027,
        pairingState = state,
    )

    private fun discovered(host: String = "10.0.0.5", port: Int = 8027) = DiscoveredInstance(
        instanceId = id,
        displayName = "Desk",
        host = host,
        port = port,
        protocolVersion = ProtocolVersion.CURRENT,
        pairingRequired = true,
    )

    @Test
    fun `confirm stores the token in the secret store and keeps metadata in the record store`() = runTest {
        store.upsert(record(state = PairingState.PAIRING_IN_PROGRESS))
        api.confirmResult = PairingConfirmResult.Success(
            PairingConfirmation("tok-1", ProtocolVersion.CURRENT, id)
        )

        val result = manager.confirmPairingCode(id, "123456")

        assertEquals(PairingState.PAIRED, result.state)
        assertEquals("tok-1", secrets.get(PairingSecretKeys.authToken(id.value)))
        assertEquals(PairingState.PAIRED, store.get(id)?.pairingState)
    }

    @Test
    fun `confirm re-keys a manual placeholder and moves its secret`() = runTest {
        store.upsert(record(placeholder, PairingState.PAIRING_IN_PROGRESS))
        secrets.put(PairingSecretKeys.authToken(placeholder.value), "stale")
        api.confirmResult = PairingConfirmResult.Success(
            PairingConfirmation("tok-2", ProtocolVersion.CURRENT, id)
        )

        manager.confirmPairingCode(placeholder, "123456")

        assertNull(store.get(placeholder))
        assertNull(secrets.get(PairingSecretKeys.authToken(placeholder.value)))
        assertEquals("tok-2", secrets.get(PairingSecretKeys.authToken(id.value)))
    }

    @Test
    fun `unpair removes the metadata and the token`() = runTest {
        store.upsert(record())
        secrets.put(PairingSecretKeys.authToken(id.value), "tok-1")

        manager.unpair(id)

        assertNull(store.get(id))
        assertNull(secrets.get(PairingSecretKeys.authToken(id.value)))
        assertEquals(listOf(id), api.revoked)
    }

    @Test
    fun `refresh endpoint keeps the token`() = runTest {
        store.upsert(record())
        secrets.put(PairingSecretKeys.authToken(id.value), "tok-1")

        val changed = manager.refreshEndpoint(discovered(host = "10.0.0.8", port = 9000))

        assertTrue(changed)
        assertEquals("10.0.0.8", store.get(id)?.lastKnownHost)
        assertEquals(9000, store.get(id)?.lastKnownPort)
        assertEquals("tok-1", secrets.get(PairingSecretKeys.authToken(id.value)))
    }

    @Test
    fun `a paired record whose secret is gone is downgraded to requires repair`() = runTest {
        store.upsert(record()) // no secret: backup restore / invalidated keystore

        val listed = manager.observePairedInstances().first()

        assertEquals(PairingState.REQUIRES_REPAIR, listed.single().pairingState)
        assertEquals(PairingState.REQUIRES_REPAIR, store.get(id)?.pairingState)
    }

    @Test
    fun `an unreadable secret store is treated as auth lost, not a crash`() = runTest {
        store.upsert(record())
        secrets.failReads = true

        val listed = manager.observePairedInstances().first()

        assertEquals(PairingState.REQUIRES_REPAIR, listed.single().pairingState)
    }

    @Test
    fun `a failed secret write after confirm leaves a repair row instead of crashing`() = runTest {
        store.upsert(record(state = PairingState.PAIRING_IN_PROGRESS))
        api.confirmResult = PairingConfirmResult.Success(
            PairingConfirmation("tok-1", ProtocolVersion.CURRENT, id)
        )
        secrets.failWrites = true

        val result = manager.confirmPairingCode(id, "123456")

        assertEquals(PairingState.REQUIRES_REPAIR, result.state)
        assertEquals(PairingState.REQUIRES_REPAIR, store.get(id)?.pairingState)
        assertNull(secrets.get(PairingSecretKeys.authToken(id.value)))
    }

    @Test
    fun `begin surfaces the desktop pairing code hint to the staged sheet`() = runTest {
        api.beginOutcome = PairingOutcome.Success("Shown on desktop, phone must ask user to confirm")

        val result = manager.beginPairing(discovered())

        assertEquals(PairingState.PAIRING_IN_PROGRESS, result.state)
        assertEquals("Shown on desktop, phone must ask user to confirm", result.pairingCodeHint)
        assertEquals(PairingState.PAIRING_IN_PROGRESS, store.get(id)?.pairingState)
    }

    @Test
    fun `a rejected code keeps the in progress record for inline retry or resume`() = runTest {
        store.upsert(record(state = PairingState.PAIRING_IN_PROGRESS))
        api.confirmResult = PairingConfirmResult.Failure("Desktop returned HTTP 403 for /pairing/confirm")

        val result = manager.confirmPairingCode(id, "000000")

        assertEquals(PairingState.PAIRING_IN_PROGRESS, result.state)
        assertTrue(result.errorDetail!!.contains("403"))
        assertEquals(PairingState.PAIRING_IN_PROGRESS, store.get(id)?.pairingState)
    }

    @Test
    fun `begin failure restores the previous record without touching its token`() = runTest {
        store.upsert(record())
        secrets.put(PairingSecretKeys.authToken(id.value), "tok-1")
        api.beginOutcome = PairingOutcome.Failure("desktop said no")

        val result = manager.beginPairing(discovered())

        assertEquals(PairingState.NOT_PAIRED, result.state)
        assertEquals(PairingState.PAIRED, store.get(id)?.pairingState)
        assertEquals("tok-1", secrets.get(PairingSecretKeys.authToken(id.value)))
    }
}

private class FakePairedInstanceStore : PairedInstanceStore {
    private val rows = MutableStateFlow<Map<InstanceId, PairedInstance>>(emptyMap())

    override fun observeAll(): Flow<List<PairedInstance>> = rows.map { it.values.toList() }

    override suspend fun getAll(): List<PairedInstance> = rows.value.values.toList()

    override suspend fun get(instanceId: InstanceId): PairedInstance? = rows.value[instanceId]

    override suspend fun upsert(instance: PairedInstance) {
        rows.value = rows.value + (instance.instanceId to instance)
    }

    override suspend fun remove(instanceId: InstanceId) {
        rows.value = rows.value - instanceId
    }

    override suspend fun markSeen(instanceId: InstanceId, atEpochMillis: Long, protocolVersion: String?) {
        rows.value[instanceId]?.let { row ->
            rows.value = rows.value + (instanceId to row.copy(
                lastSeenAtEpochMillis = atEpochMillis,
                lastProtocolVersion = protocolVersion ?: row.lastProtocolVersion,
            ))
        }
    }

    override suspend fun markConnected(instanceId: InstanceId, atEpochMillis: Long, protocolVersion: String?) {
        rows.value[instanceId]?.let { row ->
            rows.value = rows.value + (instanceId to row.copy(
                lastSeenAtEpochMillis = atEpochMillis,
                lastConnectedAtEpochMillis = atEpochMillis,
                lastProtocolVersion = protocolVersion ?: row.lastProtocolVersion,
            ))
        }
    }

    override suspend fun markUsed(instanceId: InstanceId, atEpochMillis: Long) {
        rows.value[instanceId]?.let { row ->
            rows.value = rows.value + (instanceId to row.copy(lastUsedAtEpochMillis = atEpochMillis))
        }
    }
}

/** Only the pairing/revoke surface is wired; everything else fails loudly if used. */
private class FakePairingApi : CoordinatorApi {
    var beginOutcome: PairingOutcome = PairingOutcome.Success()
    var confirmResult: PairingConfirmResult = PairingConfirmResult.Failure("not configured")
    val revoked = mutableListOf<InstanceId>()

    override suspend fun beginPairing(instanceId: InstanceId, host: String, port: Int): PairingOutcome =
        beginOutcome

    override suspend fun confirmPairing(instanceId: InstanceId, code: String): PairingConfirmResult =
        confirmResult

    override suspend fun revokePairing(instanceId: InstanceId) {
        revoked += instanceId
    }

    override fun observeConnectionState(instanceId: InstanceId): Flow<CoordinatorConnectionState> =
        MutableStateFlow(CoordinatorConnectionState.DISCONNECTED)

    override suspend fun negotiateProtocolVersion(
        instanceId: InstanceId,
        clientVersion: ProtocolVersion,
    ): ProtocolVersion = error("unused")

    override suspend fun probeVersion(instanceId: InstanceId): ProtocolOffer = error("unused")

    override suspend fun getStatus(instanceId: InstanceId): CoordinatorStatusInfo = error("unused")

    override suspend fun listRuns(instanceId: InstanceId): List<AgentRunSummary> = error("unused")

    override suspend fun pollNotifications(
        instanceId: InstanceId,
        since: Long,
        waitMs: Long,
    ): NotificationsPage = error("unused")

    override suspend fun getRunDetail(instanceId: InstanceId, runId: String): AgentRunDetail =
        error("unused")

    override suspend fun cancelRun(instanceId: InstanceId, runId: String) = error("unused")

    override suspend fun injectRunMessage(instanceId: InstanceId, runId: String, text: String): String =
        error("unused")

    override suspend fun approveRun(instanceId: InstanceId, runId: String, workflowRunId: String) =
        error("unused")

    override suspend fun rejectRun(instanceId: InstanceId, runId: String, workflowRunId: String) =
        error("unused")

    override suspend fun acceptRunEdits(
        instanceId: InstanceId,
        runId: String,
        request: ApplyEditsRequest,
    ): ApplyEditsResult = error("unused")

    override suspend fun rejectRunEdits(
        instanceId: InstanceId,
        runId: String,
        request: ApplyEditsRequest,
    ) = error("unused")

    override fun observeRemoteChat(instanceId: InstanceId): Flow<RemoteChatMessage> = error("unused")

    override suspend fun sendRemoteChatMessage(instanceId: InstanceId, text: String) = error("unused")

    override suspend fun registerAsNode(instanceId: InstanceId, payload: NodeRegisterPayload) =
        error("unused")

    override suspend fun nodeHeartbeat(
        instanceId: InstanceId,
        nodeId: String,
        load: Double,
        available: Boolean,
        models: List<String>?,
    ) = error("unused")

    override suspend fun unregisterAsNode(instanceId: InstanceId, nodeId: String) = error("unused")
}
