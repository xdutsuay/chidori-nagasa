package com.xdutsuay.chidori.coordinator.notifications

/**
 * Deep link for a needs_you system-notification tap (KMA-288 daily-use
 * follow-on). Pure String APIs so JVM unit tests stay Robolectric-free;
 * Activity/ViewModel wiring reads Intent extras then calls these.
 */
data class NeedsYouDeepLink(val instanceId: String, val runId: String)

/** Intent action for opening a needs_you run from a notification tap. */
const val ACTION_OPEN_NEEDS_YOU = "com.xdutsuay.chidori.nagasa.action.OPEN_NEEDS_YOU"

const val EXTRA_NEEDS_YOU_INSTANCE_ID =
    "com.xdutsuay.chidori.nagasa.extra.NEEDS_YOU_INSTANCE_ID"

const val EXTRA_NEEDS_YOU_RUN_ID =
    "com.xdutsuay.chidori.nagasa.extra.NEEDS_YOU_RUN_ID"

/**
 * Parse a deep link from Intent fields. Requires [ACTION_OPEN_NEEDS_YOU] and
 * non-blank instanceId + runId. Returns null for MAIN/LAUNCHER, missing
 * extras, or blank values.
 */
fun parseNeedsYouDeepLink(
    action: String?,
    instanceId: String?,
    runId: String?,
): NeedsYouDeepLink? {
    if (action != ACTION_OPEN_NEEDS_YOU) return null
    val instance = instanceId?.takeUnless { it.isBlank() } ?: return null
    val run = runId?.takeUnless { it.isBlank() } ?: return null
    return NeedsYouDeepLink(instanceId = instance, runId = run)
}

/**
 * When a deep link arrives before paired instances are loaded, hold it.
 * Returns the link once [pairedInstanceIds] contains instanceId; otherwise
 * null (still pending — caller must keep the pending value).
 * Blank instanceId/runId must never resolve.
 */
fun resolveNeedsYouDeepLink(
    pending: NeedsYouDeepLink?,
    pairedInstanceIds: Set<String>,
): NeedsYouDeepLink? {
    val link = pending ?: return null
    if (link.instanceId.isBlank() || link.runId.isBlank()) return null
    if (link.instanceId !in pairedInstanceIds) return null
    return link
}

/**
 * Process-wide pending slot so a notification tap can land before the
 * Chidori ViewModel's paired list is ready (and so phone Fragment vs tablet
 * detail ViewModels share one queue).
 */
internal object NeedsYouPendingHold {
    @Volatile
    private var pending: NeedsYouDeepLink? = null

    fun offer(link: NeedsYouDeepLink) {
        pending = link
    }

    fun peek(): NeedsYouDeepLink? = pending

    /** Drops the held link (unpaired desktop, or the user moved on). */
    fun clear() {
        pending = null
    }

    /**
     * Drops a held link when its desktop is no longer paired, so a dead link
     * can't sit in the slot forever (the inbox/deep-link fallback). Returns
     * true when something was discarded. The paired list must be loaded
     * before calling this: an empty set during startup means "unknown", not
     * "unpaired", and would throw away a perfectly good link.
     */
    fun discardIfUnpaired(pairedInstanceIds: Set<String>): Boolean {
        val link = pending ?: return false
        if (link.instanceId in pairedInstanceIds) return false
        pending = null
        return true
    }

    /**
     * Drops the held link when it belongs to [instanceId] (the desktop was just
     * unpaired), so a tap can't reopen a desktop that no longer exists.
     */
    fun discardFor(instanceId: String): Boolean {
        val link = pending ?: return false
        if (link.instanceId != instanceId) return false
        pending = null
        return true
    }

    /**
     * If [pairedInstanceIds] can resolve the held link, clear and return it.
     * Otherwise leave the pending value untouched and return null.
     */
    fun takeIfResolved(pairedInstanceIds: Set<String>): NeedsYouDeepLink? {
        val resolved = resolveNeedsYouDeepLink(pending, pairedInstanceIds) ?: return null
        pending = null
        return resolved
    }
}
