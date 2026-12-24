package com.xdutsuay.chidori.coordinator.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.xdutsuay.chidori.App
import com.xdutsuay.chidori.R
import com.xdutsuay.chidori.coordinator.model.AgentRunSummary
import com.xdutsuay.chidori.coordinator.notifications.NeedsYouDeepLink
import com.xdutsuay.chidori.coordinator.notifications.NeedsYouPendingHold
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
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
 * M5: foreground-only, per-desktop backoff, and it no longer writes the badge.
 * Ownership hardening: defers to an actively held monitor session's runs and
 * needs-you cursor instead of double-polling that desktop; keeps last known
 * rows marked stale when a desktop is unreachable.
 */
class NeedsYouInboxViewModel(application: Application) : AndroidViewModel(application) {

    private val chidoriApp = application as App
    private val feed = NeedsYouInboxFeed(
        coordinator = chidoriApp.coordinatorRepository,
        ownership = chidoriApp.needsYouOwnership,
        sessions = chidoriApp.companionSessions,
    )

    val items: StateFlow<List<NeedsYouInboxItem>> = feed.items
    val staleInstanceIds: StateFlow<Set<String>> = feed.staleInstanceIds
    val statusMessage: StateFlow<String?> = feed.statusMessage
    val loading: StateFlow<Boolean> = feed.loading

    private var pollJob: Job? = null
    private var paired = emptyList<com.xdutsuay.chidori.coordinator.model.PairedInstance>()

    init {
        viewModelScope.launch {
            chidoriApp.coordinatorRepository.observePairedInstances().collect { list ->
                paired = list
                feed.onPairedChanged(list)
                feed.refresh()
            }
        }
        viewModelScope.launch {
            chidoriApp.needsYouOwnership.owners.collect { feed.onOwnershipChanged() }
        }
        pollJob = viewModelScope.launch {
            while (isActive) {
                delay(NeedsYouInboxFeed.POLL_MS)
                feed.refresh()
            }
        }
    }

    /** Screen resumed: foreground-only polling, backoffs forgotten, immediate resync. */
    fun onForeground() {
        viewModelScope.launch { feed.onForeground() }
    }

    fun onBackground() {
        viewModelScope.launch { feed.onBackground() }
    }

    fun refresh() {
        viewModelScope.launch { feed.refresh() }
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
            feed.statusMessage.value =
                getApplication<Application>().getString(R.string.needs_you_inbox_desktop_unpaired)
            return false
        }
        NeedsYouPendingHold.offer(
            NeedsYouDeepLink(instanceId = item.instanceId, runId = item.run.runId),
        )
        return true
    }

    override fun onCleared() {
        pollJob?.cancel()
        super.onCleared()
    }
}
