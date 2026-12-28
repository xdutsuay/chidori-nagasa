package com.xdutsuay.chidori.coordinator.pairing.data

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface PairedInstanceDao {

    @Query("SELECT * FROM paired_instances ORDER BY pairedAtEpochMillis DESC")
    fun observeAll(): Flow<List<PairedInstanceEntity>>

    /** Same rows ordered by durable active-desktop recency (last used, else paired). */
    @Query(
        "SELECT * FROM paired_instances " +
            "ORDER BY COALESCE(lastUsedAtEpochMillis, pairedAtEpochMillis) DESC"
    )
    fun observeAllByLastUsed(): Flow<List<PairedInstanceEntity>>

    @Query("SELECT * FROM paired_instances ORDER BY pairedAtEpochMillis DESC")
    suspend fun getAll(): List<PairedInstanceEntity>

    @Query("SELECT * FROM paired_instances WHERE instanceId = :instanceId")
    suspend fun get(instanceId: String): PairedInstanceEntity?

    /**
     * @Upsert instead of @Insert(REPLACE): Room's REPLACE is delete-then-insert,
     * which resets the v3 metadata columns to their defaults every time a
     * pairing-state or endpoint write lands. Upsert keeps the row (and any
     * columns the caller supplies) in place.
     */
    @Upsert
    suspend fun upsert(entity: PairedInstanceEntity)

    /**
     * Records reachability without touching pairing state. The protocol
     * version is only overwritten when a fresh one is known.
     */
    @Query(
        "UPDATE paired_instances SET lastSeenAtEpochMillis = :at, " +
            "lastProtocolVersion = COALESCE(:protocolVersion, lastProtocolVersion) " +
            "WHERE instanceId = :instanceId"
    )
    suspend fun markSeen(instanceId: String, at: Long, protocolVersion: String?)

    /** A successful monitor/chat connection: also counts as seen. */
    @Query(
        "UPDATE paired_instances SET lastConnectedAtEpochMillis = :at, lastSeenAtEpochMillis = :at, " +
            "lastProtocolVersion = COALESCE(:protocolVersion, lastProtocolVersion) " +
            "WHERE instanceId = :instanceId"
    )
    suspend fun markConnected(instanceId: String, at: Long, protocolVersion: String?)

    /** The durable active-desktop selection: newest last-used row wins. */
    @Query("UPDATE paired_instances SET lastUsedAtEpochMillis = :at WHERE instanceId = :instanceId")
    suspend fun markUsed(instanceId: String, at: Long)

    @Query("DELETE FROM paired_instances WHERE instanceId = :instanceId")
    suspend fun delete(instanceId: String)
}
