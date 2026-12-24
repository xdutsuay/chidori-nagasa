package com.xdutsuay.chidori.coordinator.pairing.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.xdutsuay.chidori.coordinator.model.RemoteChatMessage

/**
 * Stable local key for a desktop's chat session until B5 introduces an
 * optional `session_id` on `WS /chat/stream` frames. Never fabricated as a
 * server value: it only partitions this phone's cache per desktop.
 */
const val DEFAULT_REMOTE_CHAT_SESSION_ID = "default"

/** Upper bound on cached chat rows kept per desktop/session (F1). */
const val REMOTE_CHAT_HISTORY_ROW_LIMIT = 1000

/**
 * Durable, phone-only cache of one remote-chat bubble (F1). Keyed by
 * `(instanceId, sessionId, messageId)` so the desktop's own message `id`
 * dedupes server echoes, reconnects and upserts; [DEFAULT_REMOTE_CHAT_SESSION_ID]
 * keeps one stable session per desktop until the wire contract adds sessions.
 *
 * Stored in `chidori_coordinator.db` (excluded from Auto Backup / device
 * transfer via `backup_rules.xml` / `data_extraction_rules.xml`). Text only:
 * never put pairing links, codes or bearer tokens in this table. No foreign
 * key to `paired_instances` (unpair deletes by [instanceId] explicitly so
 * existing v1–v3 migration tests and legacy rows stay valid).
 */
@Entity(
    tableName = "remote_chat_messages",
    primaryKeys = ["instanceId", "sessionId", "messageId"],
    indices = [
        Index(
            value = ["instanceId", "sessionId", "sentAtEpochMillis", "messageId"],
            name = "index_remote_chat_messages_order",
        ),
    ],
)
data class RemoteChatMessageEntity(
    val instanceId: String,
    val sessionId: String = DEFAULT_REMOTE_CHAT_SESSION_ID,
    val messageId: String,
    val fromUser: Boolean,
    val text: String,
    val sentAtEpochMillis: Long,
)

internal fun RemoteChatMessage.toEntity(
    instanceId: String,
    sessionId: String = DEFAULT_REMOTE_CHAT_SESSION_ID,
): RemoteChatMessageEntity = RemoteChatMessageEntity(
    instanceId = instanceId,
    sessionId = sessionId,
    messageId = id,
    fromUser = fromUser,
    text = text,
    sentAtEpochMillis = sentAtEpochMillis,
)

internal fun RemoteChatMessageEntity.toRemoteChatMessage(): RemoteChatMessage = RemoteChatMessage(
    id = messageId,
    fromUser = fromUser,
    text = text,
    sentAtEpochMillis = sentAtEpochMillis,
)
