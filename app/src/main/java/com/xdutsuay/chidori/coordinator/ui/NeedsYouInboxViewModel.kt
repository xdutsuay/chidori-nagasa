package com.xdutsuay.chidori.coordinator.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.xdutsuay.chidori.App
import com.xdutsuay.chidori.R
import com.xdutsuay.chidori.coordinator.model.AgentRunState
import com.xdutsuay.chidori.coordinator.model.AgentRunSummary
import com.xdutsuay.chidori.coordinator.model.PairedInstance
import com.xdutsuay.chidori.coordinator.notifications.DesktopPollBackoff
import com.xdutsuay.chidori.coordinator.notifications.NeedsYouDeepLink
import com.xdutsuay.chidori.coordinator.notifications.NeedsYouPendingHold
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class NeedsYouInboxItem(
    val instanceId: String,
    val displayName: String,
    val run: AgentRunSummary,
)

/**
 * One desktop's block in the inbox (M5): the header names the desktop and the
 * rows below it are that desktop's blocked runs, so two desktops with the same
 * run id stay visually distinct.
 */
data class NeedsYouInboxGroup(
    val instanceId: String,
    val displayName: String,
    val items: List<NeedsYouInboxItem>,
    val stale: Boolean = false,
)

/**
 * Groups by desktop in first-seen order (the row order inside a group is the
 * poll order). Pure so grouping is testable without Compose.
 */
fun groupNeedsYouInboxItems(
    items: List<NeedsYouInboxItem>,
    staleInstanceIds: Set<String> = emptySet(),
): List<NeedsYouInboxGroup> =
    items.groupBy { it.instanceId }.map { (instanceId, rows) ->
        NeedsYouInboxGroup(
            instanceId = instanceId,
            displayName = rows.first().displayName,
            items = rows,
            stale = instanceId in staleInstanceIds,
        )
    }

/**
 * Lists needs_you runs across paired desktops for the hub inbox.
 * Read-only listRuns polling — does not change pairing.
 *
 * M5: foreground-only, per-desktop backoff (same policy as the monitor), and
 * it no longer writes the badge (it reads the same per-desktop store the
 * badge poller owns). A desktop that goes unreachable keeps its last known
 * rows marked stale instead of vanishing.
 */
class NeedsYouInboxViewModel(app: Application) : AndroidViewModel(app) {

    private val coordinator = (app as App).coordinatorRepository

    private val _items = MutableStateFlow<List<NeedsYouInboxItem>>(emptyList())
    val items: StateFlow<List<NeedsYouInboxItem>> = _items.asStateFlow()

    private val _staleInstanceIds = MutableStateFlow<Set<String>>(emptySet())
    val staleInstanceIds: StateFlow<Set<String>> = _staleInstanceIds.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    private var pollJob: Job? = null
    private var paired: List<PairedInstance> = emptyList()
    private var foreground = true

    /** Last known rows per desktop, kept while a desktop is unreachable. */
    private val cached = mutableMapOf<String, List<NeedsYouInboxItem>>()
    private val nextPollAt = mutableMapOf<String, Long>()
    private val unreachable = mutableSetOf<String>()
    private val backoff = DesktopPollBackoff(POLL_MS)

    init {
        viewModelScope.launch {
            coordinator.observePairedInstances().collect { list ->
                paired = list
                val ids = list.mapTo(mutableSetOf()) { it.instanceId.value }
                backoff.retainOnly(ids)
                nextPollAt.keys.retainAll(ids)
                cached.keys.retainAll(ids)
                unreachable.retainAll(ids)
                refreshOnce()
            }
        }
        pollJob = viewModelScope.launch {
            while (isActive) {
                delay(POLL_MS)
                if (foreground) refreshOnce()
            }
        }
    }

    /** Screen resumed: foreground-only polling, backoffs forgotten, immediate resync. */
    fun onForeground() {
        foreground = true
        nextPollAt.clear()
        viewModelScope.launch { refreshOnce() }
    }

    fun onBackground() {
        foreground = false
    }

    fun refresh() {
        viewModelScope.launch { refreshOnce() }
    }

    /**
     * Hands the row's desktop to the deep-link slot. Returns false when that
     * desktop was unpaired since the list was fetched: the stale link is
     * cleared instead of being held forever, and the inbox stays open.
     */
    fun openItem(item: NeedsYouInboxItem): Boolean {
        val stillPaired = paired.any { it.instanceId.value == item.instanceId }
        if (!stillPaired) {
            NeedsYouPendingHold.clear()
            _statusMessage.value =
                getApplication<Application>().getString(R.string.needs_you_inbox_desktop_unpaired)
            return false
        }
        NeedsYouPendingHold.offer(
            NeedsYouDeepLink(instanceId = item.instanceId, runId = item.run.runId),
        )
        return true
    }

    private suspend fun refreshOnce() {
        if (paired.isEmpty()) {
            _items.value = emptyList()
            _staleInstanceIds.value = emptySet()
            _statusMessage.value = null
            return
        }
        _loading.value = true
        val now = System.currentTimeMillis()
        var lastError: String? = null
        for (instance in paired) {
            val id = instance.instanceId.value
            if (now < (nextPollAt[id] ?: 0L)) continue
            runCatching {
                coordinator.listRuns(instance.instanceId)
            }.onSuccess { runs ->
                cached[id] = runs
                    .filter { it.state == AgentRunState.NEEDS_YOU }
                    .map { run -> NeedsYouInboxItem(id, instance.displayName, run) }
                unreachable -= id
                nextPollAt[id] = now + backoff.onSuccess(id)
            }.onFailure { e ->
                lastError = e.message
                unreachable += id
                nextPollAt[id] = now + backoff.onFailure(id)
            }
        }
        _items.value = paired.flatMap { cached[it.instanceId.value].orEmpty() }
        _staleInstanceIds.value = unreachable.toSet()
        _statusMessage.value = if (_items.value.isEmpty() && lastError != null) lastError else null
        _loading.value = false
    }

    override fun onCleared() {
        pollJob?.cancel()
        super.onCleared()
    }

    companion object {
        private const val POLL_MS = 15_000L
    }
}
