package com.xdutsuay.chidori.coordinator.pairing.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Durable record of a paired `lclreason` instance (protocol §2.2). Kept in
 * `chidori_coordinator.db`, a database file separate from the app's main
 * `lmplayground.db` (see [CoordinatorDatabase]) so `net/coordinator` stays
 * free of any compile- or schema-time coupling to `data/AppDatabase`, per
 * `CHIDORI_PROTOCOL.md` §3.4.
 *
 * This table holds instance metadata only. The bearer auth token lives in a
 * Keystore-backed `secrets.SecretStore`, keyed by [instanceId] (v1's plaintext
 * `authToken` column was dropped by the 1 → 2 migration).
 *
 * The four nullable columns added in v3 (M2) are per-desktop connection
 * metadata: [lastUsedAtEpochMillis] doubles as the durable "active desktop"
 * selection (the newest value wins), so no separate preference record is
 * needed. They stay null for rows migrated from v2 until something writes
 * them.
 */
@Entity(tableName = "paired_instances")
data class PairedInstanceEntity(
    @PrimaryKey val instanceId: String,
    val displayName: String,
    val lastKnownHost: String,
    val lastKnownPort: Int,
    /** One of PairingState.name — stored as a string for easy manual DB inspection while debugging. */
    val pairingState: String,
    val nodeModeEnabled: Boolean,
    val pairedAtEpochMillis: Long,
    val lastSeenAtEpochMillis: Long? = null,
    val lastConnectedAtEpochMillis: Long? = null,
    val lastProtocolVersion: String? = null,
    val lastUsedAtEpochMillis: Long? = null,
)
