package com.xdutsuay.chidori.coordinator.ui

import com.xdutsuay.chidori.coordinator.ReconnectBackoff
import com.xdutsuay.chidori.coordinator.model.CoordinatorConnectionState
import com.xdutsuay.chidori.coordinator.model.PairedInstance
import com.xdutsuay.chidori.coordinator.model.RemoteChatMessage
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Everything the remote-chat surface renders for one desktop
 * (MULTI-DESKTOP-COMPANION-PLAN §2.6/§3.2, slice M4). One immutable snapshot
 * per desktop instead of seven parallel flows, so a desktop's messages,
 * draft, banner, awaiting-reply and reconnect budget can never leak into
 * another desktop's conversation.
 *
 * [desktop] is null for the "no chat open" state the UI shows by default.
 */
data class ChatUiState(
    val desktop: PairedInstance? = null,
    val messages: List<RemoteChatMessage> = emptyList(),
    val connectionState: CoordinatorConnectionState = CoordinatorConnectionState.DISCONNECTED,
    val input: String = "",
    val awaitingReply: Boolean = false,
    val reconnectAttempt: Int = 0,
    val authLost: Boolean = false,
    /** F1: ids of messages restored from the local cache, not freshly delivered. */
    val cachedMessageIds: Set<String> = emptySet(),
) {
    val isOpen: Boolean get() = desktop != null
    val hasCachedMessages: Boolean get() = cachedMessageIds.isNotEmpty()
}

/**
 * One desktop's chat session: state survives switching away (draft, messages,
 * backoff attempt) while the socket pair ([streamJob]/[connectionJob]) only
 * exists while this session is the visible one. Main-dispatcher only, like the
 * ViewModel that owns it.
 */
internal class ChatSession(instance: PairedInstance) {
    val instanceId: String = instance.instanceId.value

    var instance: PairedInstance = instance
        private set

    private val _state = MutableStateFlow(ChatUiState(desktop = instance))
    val state: StateFlow<ChatUiState> = _state.asStateFlow()

    /** This desktop's own reconnect budget; a failure here never advances another's. */
    val backoff = ReconnectBackoff()

    /** Wakes the reconnect wait early for "Retry now". */
    val wake = Channel<Unit>(Channel.CONFLATED)

    var streamJob: Job? = null
    var connectionJob: Job? = null

    /** F1: one best-effort Room restore per desktop session, not per switch. */
    var historyRestoreStarted: Boolean = false

    /** Set on unpair; suppresses in-flight best-effort cache writes. */
    @Volatile
    var cacheInvalidated: Boolean = false

    fun updateInstance(updated: PairedInstance) {
        // Room re-emits paired rows on every metadata write (a probe's lastSeen),
        // but chat only renders identity/endpoint/pairing fields: keep the
        // snapshot stable so the chat doesn't recompose every few seconds.
        val chatVisibleChange =
            updated.displayName != instance.displayName ||
                updated.lastKnownHost != instance.lastKnownHost ||
                updated.lastKnownPort != instance.lastKnownPort ||
                updated.pairingState != instance.pairingState
        instance = updated
        if (chatVisibleChange) {
            _state.value = _state.value.copy(desktop = updated)
        }
    }

    fun update(transform: (ChatUiState) -> ChatUiState) {
        _state.value = transform(_state.value)
    }

    /**
     * Stops the socket pair but keeps the conversation, draft and backoff for
     * when the user comes back. The banner may not keep claiming a live
     * connection once nothing is connected.
     */
    fun stopStreams() {
        streamJob?.cancel()
        streamJob = null
        connectionJob?.cancel()
        connectionJob = null
        while (wake.tryReceive().isSuccess) {
            // drop stale wake-ups from the previous socket
        }
        update {
            it.copy(
                connectionState = CoordinatorConnectionState.DISCONNECTED,
                awaitingReply = false,
            )
        }
    }
}

/**
 * The per-desktop chat sessions, keyed by instance id (M4). Pure bookkeeping
 * so keying, draft preservation and unpair cleanup are unit-testable without
 * a ViewModel.
 */
internal class ChatSessionRegistry {
    private val sessions = mutableMapOf<String, ChatSession>()

    /** Existing session for [instance], or a fresh one; always refreshes the record. */
    fun sessionFor(instance: PairedInstance): ChatSession =
        sessions.getOrPut(instance.instanceId.value) { ChatSession(instance) }
            .also { it.updateInstance(instance) }

    fun get(instanceId: String): ChatSession? = sessions[instanceId]

    fun remove(instanceId: String): ChatSession? = sessions.remove(instanceId)?.also {
        it.cacheInvalidated = true
    }

    /** Drops sessions for unpaired desktops (their sockets and drafts go with them). */
    fun retainOnly(instanceIds: Set<String>) {
        (sessions.keys - instanceIds).toList().forEach { id ->
            sessions.remove(id)?.let { removed ->
                removed.cacheInvalidated = true
                removed.stopStreams()
            }
        }
    }

    /**
     * Reconciles with the paired list: unpaired desktops lose their session,
     * the rest get the fresh record (display name, endpoint, pairing state).
     */
    fun sync(paired: List<PairedInstance>) {
        val byId = paired.associateBy { it.instanceId.value }
        retainOnly(byId.keys)
        sessions.values.forEach { session ->
            byId[session.instanceId]?.let(session::updateInstance)
        }
    }

    fun all(): List<ChatSession> = sessions.values.toList()
}
