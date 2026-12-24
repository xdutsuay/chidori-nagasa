package com.xdutsuay.chidori.coordinator.ui

import com.xdutsuay.chidori.coordinator.model.RemoteChatMessage
import com.xdutsuay.chidori.coordinator.pairing.data.REMOTE_CHAT_HISTORY_ROW_LIMIT

/**
 * Pure merge/provenance logic for F1's durable remote chat cache.
 *
 * The desktop message [RemoteChatMessage.id] is the only stable identity we
 * have on the 1.2.0 wire (no `session_id` yet), so cached rows and live frames
 * are deduped by that id with live frames winning. Ordering is
 * `(sentAtEpochMillis, id)` and the rendered list is capped at
 * [REMOTE_CHAT_HISTORY_ROW_LIMIT]. Cached-only entries carry their id in
 * [RemoteChatHistoryState.cachedMessageIds] so the UI can label them as
 * "cached" and never claim fresh delivery after process death.
 */
internal data class RemoteChatHistoryState(
    val messages: List<RemoteChatMessage> = emptyList(),
    val cachedMessageIds: Set<String> = emptySet(),
) {
    val hasCachedMessages: Boolean get() = cachedMessageIds.isNotEmpty()
}

private data class Entry(
    val message: RemoteChatMessage,
    val cached: Boolean,
)

private val MESSAGE_ORDER = compareBy<Entry> { it.message.sentAtEpochMillis }
    .thenBy { it.message.id }

/** Merges cached rows with live messages; live wins on equal desktop id. */
internal fun mergeRemoteChatHistory(
    cached: List<RemoteChatMessage>,
    live: List<RemoteChatMessage>,
    limit: Int = REMOTE_CHAT_HISTORY_ROW_LIMIT,
): RemoteChatHistoryState {
    val byId = LinkedHashMap<String, Entry>(cached.size + live.size)
    cached.forEach { byId[it.id] = Entry(it, cached = true) }
    live.forEach { byId[it.id] = Entry(it, cached = false) }
    val ordered = byId.values
        .sortedWith(MESSAGE_ORDER)
        .takeLast(limit.coerceAtLeast(0))
    return RemoteChatHistoryState(
        messages = ordered.map { it.message },
        cachedMessageIds = ordered.filter { it.cached }.mapTo(mutableSetOf()) { it.message.id },
    )
}

/**
 * Which coalesced bubble a live frame affects, so the cache stores one row per
 * rendered bubble rather than one row per word-sized assistant delta.
 * Mirrors [coalesceRemoteChat]'s rules.
 */
internal fun coalesceRemoteChatForPersistence(
    existing: List<RemoteChatMessage>,
    incoming: RemoteChatMessage,
): RemoteChatMessage {
    val sameId = existing.any { it.id == incoming.id }
    val appendedToLast = !sameId && !incoming.fromUser &&
        existing.lastOrNull()?.fromUser == false
    return if (appendedToLast) {
        coalesceRemoteChat(existing, incoming).last()
    } else {
        incoming
    }
}

/**
 * Applies one live frame to a merged history: coalesces as the UI does, drops
 * cached provenance from the touched bubble (it is now fresh), and enforces
 * the display cap.
 */
internal fun appendLiveRemoteChat(
    state: RemoteChatHistoryState,
    incoming: RemoteChatMessage,
    limit: Int = REMOTE_CHAT_HISTORY_ROW_LIMIT,
): RemoteChatHistoryState {
    val merged = coalesceRemoteChat(state.messages, incoming)
    val touchedId = coalesceRemoteChatForPersistence(state.messages, incoming).id
    val capped = merged.takeLast(limit.coerceAtLeast(0))
    val liveIds = capped.mapTo(mutableSetOf()) { it.id }
    return RemoteChatHistoryState(
        messages = capped,
        cachedMessageIds = (state.cachedMessageIds - touchedId) intersect liveIds,
    )
}
