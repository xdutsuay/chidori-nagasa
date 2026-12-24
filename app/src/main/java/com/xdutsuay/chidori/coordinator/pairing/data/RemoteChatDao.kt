package com.xdutsuay.chidori.coordinator.pairing.data

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * Room access for the phone-only remote chat cache (F1). All orderings are
 * `sentAtEpochMillis ASC, messageId ASC` (then `id` in the UI merge) so server
 * echoes with identical timestamps still have a deterministic order.
 */
@Dao
interface RemoteChatDao {

    @Query(
        "SELECT * FROM remote_chat_messages " +
            "WHERE instanceId = :instanceId AND sessionId = :sessionId " +
            "ORDER BY sentAtEpochMillis ASC, messageId ASC",
    )
    fun observeSession(
        instanceId: String,
        sessionId: String = DEFAULT_REMOTE_CHAT_SESSION_ID,
    ): Flow<List<RemoteChatMessageEntity>>

    @Query(
        "SELECT * FROM remote_chat_messages " +
            "WHERE instanceId = :instanceId AND sessionId = :sessionId " +
            "ORDER BY sentAtEpochMillis ASC, messageId ASC",
    )
    suspend fun getSession(
        instanceId: String,
        sessionId: String = DEFAULT_REMOTE_CHAT_SESSION_ID,
    ): List<RemoteChatMessageEntity>

    @Query("SELECT * FROM remote_chat_messages ORDER BY instanceId, sessionId, sentAtEpochMillis, messageId")
    suspend fun getAll(): List<RemoteChatMessageEntity>

    /**
     * `@Upsert` rather than `@Insert(ON CONFLICT REPLACE)`: an UPDATE in place
     * never drops other columns and keeps the row's identity stable when the
     * desktop grows a streamed message under the same `id`.
     */
    @Upsert
    suspend fun upsert(entity: RemoteChatMessageEntity)

    @Upsert
    suspend fun upsertAll(entities: List<RemoteChatMessageEntity>)

    /** Unpair cleanup: removes every cached session for one desktop. */
    @Query("DELETE FROM remote_chat_messages WHERE instanceId = :instanceId")
    suspend fun deleteForInstance(instanceId: String)

    @Query(
        "DELETE FROM remote_chat_messages " +
            "WHERE instanceId = :instanceId AND sessionId = :sessionId",
    )
    suspend fun deleteForSession(
        instanceId: String,
        sessionId: String = DEFAULT_REMOTE_CHAT_SESSION_ID,
    )

    /**
     * Bounds growth by keeping the newest [keepCount] rows of one session
     * (with only the default session today, that is per-desktop). `messageId`
     * is unique inside a `(instanceId, sessionId)`, so `NOT IN` is exact.
     */
    @Query(
        "DELETE FROM remote_chat_messages " +
            "WHERE instanceId = :instanceId AND sessionId = :sessionId " +
            "AND messageId NOT IN (" +
            "SELECT messageId FROM remote_chat_messages " +
            "WHERE instanceId = :instanceId AND sessionId = :sessionId " +
            "ORDER BY sentAtEpochMillis DESC, messageId DESC LIMIT :keepCount" +
            ")",
    )
    suspend fun trimOldest(
        instanceId: String,
        sessionId: String = DEFAULT_REMOTE_CHAT_SESSION_ID,
        keepCount: Int = REMOTE_CHAT_HISTORY_ROW_LIMIT,
    )
}
