package com.xdutsuay.chidori.coordinator.pairing

import com.xdutsuay.chidori.coordinator.model.DiscoveredInstance
import com.xdutsuay.chidori.coordinator.model.InstanceId
import com.xdutsuay.chidori.coordinator.model.PairedInstance
import com.xdutsuay.chidori.coordinator.model.PairingState
import com.xdutsuay.chidori.coordinator.pairing.data.PairedInstanceDao
import com.xdutsuay.chidori.coordinator.pairing.data.PairedInstanceEntity
import com.xdutsuay.chidori.coordinator.transport.CoordinatorApi
import com.xdutsuay.chidori.coordinator.transport.PairingConfirmResult
import com.xdutsuay.chidori.coordinator.transport.PairingConfirmation
import com.xdutsuay.chidori.coordinator.transport.PairingOutcome
import com.xdutsuay.chidori.secrets.SecretStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

/**
 * Outcome of a pairing attempt. [errorDetail] carries the transport-level
 * reason (e.g. `IOException: Cleartext HTTP traffic to 192.168.1.5 not
 * permitted`) so the UI can show something more actionable than "it
 * failed" — see ChidoriViewModel.lastPairingError.
 */
data class PairingAttemptResult(
    val state: PairingState,
    val errorDetail: String? = null,
    val pairingCodeHint: String? = null,
    /** Protocol version reported by `/pairing/confirm`, for the Connected stage. */
    val protocolVersion: String? = null,
    /** Categorised failure for the S6a link sheet (null on success). */
    val linkFailure: PairingLinkFailure? = null,
)

/** Why a pairing-link confirm failed, for honest inline recovery wording. */
enum class PairingLinkFailure {
    /** 403/404 on /pairing/confirm: expired, already used, or wrong instance. */
    EXPIRED_OR_USED,
    /** Transport error: wrong Wi-Fi, desktop listener off, or wrong port. */
    UNREACHABLE,
    /** Other desktop response (e.g. 200 without auth_token). */
    OTHER,
}

/**
 * Namespaced keys for companion secrets kept in [SecretStore]. Shared by the
 * pairing runtime and the Room migration so both address the same entry.
 */
internal object PairingSecretKeys {
    private const val AUTH_TOKEN_PREFIX = "pairing.token."

    fun authToken(instanceId: String): String = AUTH_TOKEN_PREFIX + instanceId
}

/**
 * The trust handshake between this phone and a `lclreason` desktop
 * instance (protocol §2.2). No silent/automatic trust of a
 * newly-discovered instance — every first connection requires an explicit
 * pairing code/QR confirmation.
 */
interface PairingManager {
    fun observePairedInstances(): Flow<List<PairedInstance>>

    /** Begins pairing against a discovered (or manually-entered) instance. */
    suspend fun beginPairing(instance: DiscoveredInstance): PairingAttemptResult

    /** Confirms a pairing code shown by the desktop app. */
    suspend fun confirmPairingCode(instanceId: InstanceId, code: String): PairingAttemptResult

    /**
     * S6a: redeems a parsed [PairingLink] directly at its `host:port` via
     * `/pairing/confirm` — no `/pairing/begin`. Default keeps custom fakes
     * backward compatible.
     */
    suspend fun confirmPairingLink(link: PairingLink): PairingAttemptResult =
        error("Link pairing is not implemented by this PairingManager")

    /**
     * Re-points an already-paired instance at a freshly discovered
     * host:port. DHCP leases and Wi-Fi changes move desktops; protocol §2.2
     * keys trust by `instance_id`, not IP, so the stored endpoint follows
     * discovery instead of going stale. Returns true when a record changed.
     */
    suspend fun refreshEndpoint(instance: DiscoveredInstance): Boolean

    /**
     * Revokes a pairing. Per protocol §2.2, revocation must take effect on
     * the phone's *next request*, not next launch — callers must not cache
     * "is paired" state past what this store reports.
     */
    suspend fun unpair(instanceId: InstanceId)

    /**
     * The desktop answered 401/403 for the stored token (expired or revoked):
     * keep the record and its endpoint but flag it as needing a re-pair so
     * the UI shows "Re-pair" instead of an endless reconnect. The token entry
     * stays until a successful re-pair overwrites it or the user unpairs.
     */
    suspend fun markRequiresRepair(instanceId: InstanceId)
}

/**
 * Where paired-instance *metadata* lives — a thin mapper over
 * [PairedInstanceDao] (Room, `chidori_coordinator.db`; see
 * `pairing/data/CoordinatorDatabase.kt`). Kept as a separate interface from
 * [PairingManager] so the persistence choice doesn't leak into pairing-flow
 * logic, and so tests can swap in a fake without touching Room. Bearer tokens
 * are not stored here; they live in [SecretStore].
 */
interface PairedInstanceStore {
    fun observeAll(): Flow<List<PairedInstance>>
    suspend fun getAll(): List<PairedInstance>
    suspend fun get(instanceId: InstanceId): PairedInstance?
    suspend fun upsert(instance: PairedInstance)
    suspend fun remove(instanceId: InstanceId)

    /** Records reachability (probe success) and the version it reported. */
    suspend fun markSeen(instanceId: InstanceId, atEpochMillis: Long, protocolVersion: String? = null)

    /** Records a successful monitor/chat connection (also counts as seen). */
    suspend fun markConnected(instanceId: InstanceId, atEpochMillis: Long, protocolVersion: String? = null)

    /** Records that the user monitored/chatted with this desktop (active selection). */
    suspend fun markUsed(instanceId: InstanceId, atEpochMillis: Long)
}

class RoomPairedInstanceStore(private val dao: PairedInstanceDao) : PairedInstanceStore {

    override fun observeAll(): Flow<List<PairedInstance>> =
        dao.observeAll().map { list -> list.map { it.toModel() } }

    override suspend fun getAll(): List<PairedInstance> = dao.getAll().map { it.toModel() }

    override suspend fun get(instanceId: InstanceId): PairedInstance? =
        dao.get(instanceId.value)?.toModel()

    /**
     * Read-modify-write: the DAO upsert is @Upsert (no delete+insert), and any
     * metadata the incoming model doesn't carry is kept from the stored row,
     * so a pairing-state or endpoint write can never wipe lastSeen /
     * lastUsed / lastProtocolVersion.
     */
    override suspend fun upsert(instance: PairedInstance) {
        val existing = dao.get(instance.instanceId.value)
        dao.upsert(
            PairedInstanceEntity(
                instanceId = instance.instanceId.value,
                displayName = instance.displayName,
                lastKnownHost = instance.lastKnownHost,
                lastKnownPort = instance.lastKnownPort,
                pairingState = instance.pairingState.name,
                nodeModeEnabled = instance.nodeModeEnabled,
                pairedAtEpochMillis = existing?.pairedAtEpochMillis ?: System.currentTimeMillis(),
                lastSeenAtEpochMillis = instance.lastSeenAtEpochMillis ?: existing?.lastSeenAtEpochMillis,
                lastConnectedAtEpochMillis =
                    instance.lastConnectedAtEpochMillis ?: existing?.lastConnectedAtEpochMillis,
                lastProtocolVersion = instance.lastProtocolVersion ?: existing?.lastProtocolVersion,
                lastUsedAtEpochMillis = instance.lastUsedAtEpochMillis ?: existing?.lastUsedAtEpochMillis,
            )
        )
    }

    override suspend fun remove(instanceId: InstanceId) {
        dao.delete(instanceId.value)
    }

    override suspend fun markSeen(instanceId: InstanceId, atEpochMillis: Long, protocolVersion: String?) {
        dao.markSeen(instanceId.value, atEpochMillis, protocolVersion)
    }

    override suspend fun markConnected(instanceId: InstanceId, atEpochMillis: Long, protocolVersion: String?) {
        dao.markConnected(instanceId.value, atEpochMillis, protocolVersion)
    }

    override suspend fun markUsed(instanceId: InstanceId, atEpochMillis: Long) {
        dao.markUsed(instanceId.value, atEpochMillis)
    }

    private fun PairedInstanceEntity.toModel() = PairedInstance(
        instanceId = InstanceId(instanceId),
        displayName = displayName,
        lastKnownHost = lastKnownHost,
        lastKnownPort = lastKnownPort,
        pairingState = runCatching { PairingState.valueOf(pairingState) }.getOrDefault(PairingState.REQUIRES_REPAIR),
        nodeModeEnabled = nodeModeEnabled,
        pairedAtEpochMillis = pairedAtEpochMillis,
        lastSeenAtEpochMillis = lastSeenAtEpochMillis,
        lastConnectedAtEpochMillis = lastConnectedAtEpochMillis,
        lastProtocolVersion = lastProtocolVersion,
        lastUsedAtEpochMillis = lastUsedAtEpochMillis,
    )
}

/**
 * Real pairing-flow implementation against [CoordinatorApi], written to
 * WIRE_CONTRACT.md's draft `/pairing/begin` + `/pairing/confirm` shape.
 * That draft is not yet reconciled with `lclreason`'s actual API (see
 * WIRE_CONTRACT.md's closing section) — treat this as implementing a
 * proposal, not a verified-working contract, until that reconciliation
 * happens and this file is revisited.
 *
 * Bearer tokens are routed through the portable [SecretStore] (Keystore-backed
 * on Android), never through Room. A missing/unreadable secret is treated as
 * auth lost: the record is flagged [PairingState.REQUIRES_REPAIR] and the user
 * re-pairs; nothing in this class throws because of Keystore state.
 */
class PairingManagerImpl(
    private val store: PairedInstanceStore,
    private val api: CoordinatorApi,
    private val secretStore: SecretStore,
) : PairingManager {

    override fun observePairedInstances(): Flow<List<PairedInstance>> =
        store.observeAll().onStart { reconcileSecrets() }

    override suspend fun beginPairing(instance: DiscoveredInstance): PairingAttemptResult {
        val previous = store.get(instance.instanceId)
        store.upsert(
            PairedInstance(
                instanceId = instance.instanceId,
                displayName = instance.displayName,
                lastKnownHost = instance.host,
                lastKnownPort = instance.port,
                pairingState = PairingState.PAIRING_IN_PROGRESS,
            )
        )
        return when (val outcome = api.beginPairing(instance.instanceId, instance.host, instance.port)) {
            is PairingOutcome.Success -> PairingAttemptResult(
                PairingState.PAIRING_IN_PROGRESS,
                pairingCodeHint = outcome.pairingCodeHint,
            )
            is PairingOutcome.Failure -> {
                // Roll back the optimistic row: a failed /pairing/begin must
                // not leave a ghost "pairing" entry in the Paired list.
                when (val rollback = beginPairingRollback(previous, instance.instanceId)) {
                    is BeginPairingRollback.Remove -> store.remove(rollback.instanceId)
                    is BeginPairingRollback.Restore -> store.upsert(rollback.previous)
                }
                PairingAttemptResult(PairingState.NOT_PAIRED, outcome.reason)
            }
        }
    }

    override suspend fun refreshEndpoint(instance: DiscoveredInstance): Boolean {
        val merged = mergedDiscoveredEndpoint(store.get(instance.instanceId), instance) ?: return false
        // Metadata only: the bearer token in SecretStore is untouched.
        store.upsert(merged)
        return true
    }

    override suspend fun confirmPairingCode(instanceId: InstanceId, code: String): PairingAttemptResult {
        val existing = store.get(instanceId)
            ?: return PairingAttemptResult(PairingState.NOT_PAIRED, "No pairing in progress for this instance")
        return when (val outcome = api.confirmPairing(instanceId, code)) {
            is PairingConfirmResult.Success -> commitConfirmation(existing, outcome.confirmation)
            is PairingConfirmResult.Failure -> {
                // A wrong/expired code must keep the in-progress record so the
                // staged sheet can show an inline error, retry the code without
                // re-running /pairing/begin, or be resumed/cancelled cleanly
                // after dismissal (no NOT_PAIRED ghost row).
                store.upsert(existing.copy(pairingState = PairingState.PAIRING_IN_PROGRESS))
                PairingAttemptResult(PairingState.PAIRING_IN_PROGRESS, outcome.reason)
            }
        }
    }

    override suspend fun confirmPairingLink(link: PairingLink): PairingAttemptResult {
        val previous = store.get(link.instanceId)
        // Optimistic row so the sheet can show the target while confirm is in
        // flight; rolled back on any failure (spec §2.3 step 2 & 4).
        val optimistic = PairedInstance(
            instanceId = link.instanceId,
            displayName = link.displayName,
            lastKnownHost = link.host,
            lastKnownPort = link.port,
            pairingState = PairingState.PAIRING_IN_PROGRESS,
        )
        store.upsert(optimistic)
        // No /pairing/begin — the desktop pre-seeded this one-time challenge.
        return when (val outcome = api.confirmPairingAt(link.host, link.port, link.code)) {
            is PairingConfirmResult.Success -> commitConfirmation(optimistic, outcome.confirmation)
            is PairingConfirmResult.Failure -> {
                when (val rollback = beginPairingRollback(previous, link.instanceId)) {
                    is BeginPairingRollback.Remove -> store.remove(rollback.instanceId)
                    is BeginPairingRollback.Restore -> store.upsert(rollback.previous)
                }
                val failure = when {
                    outcome.statusCode == 403 || outcome.statusCode == 404 -> PairingLinkFailure.EXPIRED_OR_USED
                    outcome.isNetworkError -> PairingLinkFailure.UNREACHABLE
                    else -> PairingLinkFailure.OTHER
                }
                PairingAttemptResult(
                    PairingState.NOT_PAIRED,
                    errorDetail = outcome.reason,
                    linkFailure = failure,
                )
            }
        }
    }

    /**
     * Shared success bookkeeping for both pairing paths: re-key the record and
     * its Keystore secret to the server-asserted instance_id (protocol §2.2),
     * store the bearer token outside Room, and fail closed to REQUIRES_REPAIR
     * when secure storage is unavailable.
     */
    private suspend fun commitConfirmation(
        record: PairedInstance,
        result: PairingConfirmation,
    ): PairingAttemptResult {
        val confirmedId = result.instanceId ?: record.instanceId
        if (confirmedId != record.instanceId) {
            store.remove(record.instanceId)
            deleteSecretQuietly(record.instanceId)
        }
        val paired = record.copy(instanceId = confirmedId, pairingState = PairingState.PAIRED)
        store.upsert(paired)
        val stored = runCatching {
            secretStore.put(PairingSecretKeys.authToken(confirmedId.value), result.authToken)
        }
        return if (stored.isSuccess) {
            PairingAttemptResult(
                PairingState.PAIRED,
                protocolVersion = result.protocolVersion.value,
            )
        } else {
            // Paired on the desktop but the token can't be kept securely
            // here: say "re-pair" rather than pretending we're connected.
            store.upsert(paired.copy(pairingState = PairingState.REQUIRES_REPAIR))
            PairingAttemptResult(
                PairingState.REQUIRES_REPAIR,
                "Secure token storage is unavailable on this device",
            )
        }
    }

    override suspend fun unpair(instanceId: InstanceId) {
        // Best-effort remote revocation first so the desktop side also
        // drops the token; local removal happens regardless of whether the
        // network call succeeds, since protocol §2.2 requires unpair to
        // take effect on this phone's next request no matter what.
        runCatching { api.revokePairing(instanceId) }
        store.remove(instanceId)
        deleteSecretQuietly(instanceId)
    }

    override suspend fun markRequiresRepair(instanceId: InstanceId) {
        val flagged = requiresRepairRecord(store.get(instanceId)) ?: return
        store.upsert(flagged)
    }

    /**
     * Keeps "paired" rows honest when the Keystore entry is gone (app restored
     * from a backup, lock-screen change invalidated the key, prefs wiped):
     * a PAIRED record without a readable token can never authenticate, so it
     * is downgraded to [PairingState.REQUIRES_REPAIR] ("Re-pair" CTA) instead
     * of looping on 401s. Never throws for secret-store failures.
     */
    private suspend fun reconcileSecrets() {
        store.getAll().forEach { record ->
            if (record.pairingState != PairingState.PAIRED) return@forEach
            val token = runCatching {
                secretStore.get(PairingSecretKeys.authToken(record.instanceId.value))
            }.getOrNull()
            if (token == null) {
                store.upsert(record.copy(pairingState = PairingState.REQUIRES_REPAIR))
            }
        }
    }

    private fun deleteSecretQuietly(instanceId: InstanceId) {
        runCatching { secretStore.delete(PairingSecretKeys.authToken(instanceId.value)) }
    }
}

/**
 * The record to write when the desktop rejected the token (401/403), or null
 * when there is nothing to change (unknown record, already flagged). Pure so
 * the auth-lost bookkeeping is testable without Room.
 */
internal fun requiresRepairRecord(existing: PairedInstance?): PairedInstance? {
    if (existing == null || existing.pairingState == PairingState.REQUIRES_REPAIR) return null
    return existing.copy(pairingState = PairingState.REQUIRES_REPAIR)
}

/**
 * The paired record with a fresh endpoint from discovery, or null when
 * nothing needs writing (not paired, or already pointing at that address).
 * Pure so the stale-IP refresh is testable without Room or a live API.
 */
internal fun mergedDiscoveredEndpoint(
    existing: PairedInstance?,
    discovered: DiscoveredInstance,
): PairedInstance? {
    if (existing == null) return null
    val displayName = discovered.displayName.ifBlank { existing.displayName }
    val unchanged = existing.lastKnownHost == discovered.host &&
        existing.lastKnownPort == discovered.port &&
        existing.displayName == displayName
    if (unchanged) return null
    return existing.copy(
        displayName = displayName,
        lastKnownHost = discovered.host,
        lastKnownPort = discovered.port,
    )
}

/** What to do with the optimistic row when `/pairing/begin` fails. */
internal sealed interface BeginPairingRollback {
    /** No prior record: drop the placeholder entirely. */
    data class Remove(val instanceId: InstanceId) : BeginPairingRollback

    /** A record existed before (e.g. re-pair): restore it exactly. */
    data class Restore(val previous: PairedInstance) : BeginPairingRollback
}

internal fun beginPairingRollback(
    previous: PairedInstance?,
    attempted: InstanceId,
): BeginPairingRollback =
    if (previous == null) BeginPairingRollback.Remove(attempted)
    else BeginPairingRollback.Restore(previous)
