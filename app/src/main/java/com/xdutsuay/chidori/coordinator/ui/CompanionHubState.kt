package com.xdutsuay.chidori.coordinator.ui

import com.xdutsuay.chidori.coordinator.model.InstanceId
import com.xdutsuay.chidori.coordinator.model.PairedInstance
import com.xdutsuay.chidori.coordinator.model.PairingState

/**
 * Pure UI logic for the multi-desktop Companion hub (MULTI-DESKTOP-COMPANION-PLAN
 * §2.2–§2.7, slice M3): one desktop's effective chip state, the aggregate
 * counts behind the header, and the durable-metadata buckets the row/detail
 * humanize. Extracted from the composables so it is unit-testable without
 * Paparazzi.
 */

/**
 * Coarse age bucket for durable "last seen / last connected" stamps. The
 * composable maps each case to a `strings.xml` entry (plurals for counts), so
 * no user-facing text lives here.
 */
internal sealed interface RelativeAge {
    data object JustNow : RelativeAge
    data class Minutes(val count: Int) : RelativeAge
    data class Hours(val count: Int) : RelativeAge
    data class Days(val count: Int) : RelativeAge
}

/**
 * Age of [thenEpochMillis] at [nowEpochMillis], or null when there is no
 * usable stamp (never recorded, or the sentinel 0). A future stamp means
 * clock skew between phone and desktop metadata: "just now" is the honest
 * floor, never a negative age.
 */
internal fun relativeAge(nowEpochMillis: Long, thenEpochMillis: Long?): RelativeAge? {
    if (thenEpochMillis == null || thenEpochMillis <= 0L) return null
    val delta = nowEpochMillis - thenEpochMillis
    if (delta < 60_000L) return RelativeAge.JustNow
    val minutes = delta / 60_000L
    if (minutes < 60L) return RelativeAge.Minutes(minutes.toInt())
    val hours = delta / 3_600_000L
    if (hours < 24L) return RelativeAge.Hours(hours.toInt())
    return RelativeAge.Days((delta / 86_400_000L).toInt())
}

/**
 * Durable metadata a row/detail can show, already bucketed for formatting.
 * [lastSeen] is suppressed when it is not newer than [lastConnected]: a
 * successful connection writes both stamps, so showing both would just read
 * "seen 2 min ago · connected 2 min ago".
 */
internal data class DesktopMetadata(
    val lastSeen: RelativeAge? = null,
    val lastConnected: RelativeAge? = null,
    val protocolVersion: String? = null,
) {
    val isEmpty: Boolean
        get() = lastSeen == null && lastConnected == null && protocolVersion == null
}

internal fun desktopMetadata(desktop: PairedInstance, nowEpochMillis: Long): DesktopMetadata {
    val seenAt = desktop.lastSeenAtEpochMillis
    val connectedAt = desktop.lastConnectedAtEpochMillis
    return DesktopMetadata(
        lastSeen = if (seenAt != null && (connectedAt == null || seenAt > connectedAt)) {
            relativeAge(nowEpochMillis, seenAt)
        } else {
            null
        },
        lastConnected = relativeAge(nowEpochMillis, connectedAt),
        protocolVersion = desktop.lastProtocolVersion?.takeIf { it.isNotBlank() },
    )
}

/**
 * One paired desktop as the hub row/detail renders it. [state] folds the
 * pairing and repair flags into the chip state; [requiresRepairRecord]
 * distinguishes "the desktop restarted and changed its instance id" from
 * "the token was revoked" because they need different words even though both
 * mean re-pair.
 */
internal data class DesktopRowState(
    val state: CompanionLinkState,
    val isPairing: Boolean,
    val requiresRepairRecord: Boolean,
    val canReconnect: Boolean,
    /** False when this desktop has not been probed in this screen session (starved or fresh). */
    val hasProbe: Boolean,
) {
    val needsRepair: Boolean
        get() = state == CompanionLinkState.AUTH_LOST || requiresRepairRecord
}

internal fun desktopRowState(
    paired: PairedInstance,
    link: CompanionLinkInfo?,
    isPairing: Boolean,
): DesktopRowState {
    val requiresRepair = paired.pairingState == PairingState.REQUIRES_REPAIR
    // A stored PAIRING_IN_PROGRESS row with no active sheet is unfinished,
    // not "unchecked": the hub offers Resume pairing / Cancel pairing for it.
    val effectivePairing = isPairing || paired.pairingState == PairingState.PAIRING_IN_PROGRESS
    val state = when {
        effectivePairing -> CompanionLinkState.PAIRING
        link?.state == CompanionLinkState.AUTH_LOST -> CompanionLinkState.AUTH_LOST
        // A record left over from a desktop restart can never authenticate
        // until it is paired again: same urgency as a revoked token.
        requiresRepair -> CompanionLinkState.AUTH_LOST
        else -> link?.state ?: CompanionLinkState.DISCONNECTED
    }
    return DesktopRowState(
        state = state,
        isPairing = effectivePairing,
        requiresRepairRecord = requiresRepair,
        canReconnect = !effectivePairing &&
            paired.pairingState == PairingState.PAIRED &&
            state != CompanionLinkState.CONNECTED &&
            state != CompanionLinkState.AUTH_LOST &&
            state != CompanionLinkState.UPDATE_REQUIRED,
        hasProbe = link != null,
    )
}

/**
 * Link infos folded from the same effective row states the list renders, so
 * the aggregate summary agrees with the rows (e.g. a requires-repair record
 * counts as auth lost even before its first probe).
 */
internal fun summaryLinks(
    paired: List<PairedInstance>,
    links: Map<String, CompanionLinkInfo>,
    pairingInProgressFor: InstanceId? = null,
): List<CompanionLinkInfo> = paired.map { desktop ->
    CompanionLinkInfo(
        state = desktopRowState(
            paired = desktop,
            link = links[desktop.instanceId.value],
            isPairing = desktop.instanceId == pairingInProgressFor,
        ).state,
    )
}

/** Aggregate counts behind the hub header ("2 of 3 desktops online"). */
internal data class DesktopCounts(
    val total: Int = 0,
    val online: Int = 0,
    val reconnecting: Int = 0,
    val offline: Int = 0,
    val needsRepair: Int = 0,
    val updateRequired: Int = 0,
    val pairing: Int = 0,
    /** Paired but not probed yet in this session (beyond the probe cap, or fresh). */
    val unchecked: Int = 0,
)

internal fun desktopCounts(
    paired: List<PairedInstance>,
    links: Map<String, CompanionLinkInfo>,
    pairingInProgressFor: InstanceId? = null,
): DesktopCounts {
    var online = 0
    var reconnecting = 0
    var offline = 0
    var needsRepair = 0
    var updateRequired = 0
    var pairing = 0
    var unchecked = 0
    paired.forEach { desktop ->
        val row = desktopRowState(
            paired = desktop,
            link = links[desktop.instanceId.value],
            isPairing = desktop.instanceId == pairingInProgressFor,
        )
        when (row.state) {
            CompanionLinkState.CONNECTED -> online++
            CompanionLinkState.RECONNECTING -> reconnecting++
            CompanionLinkState.ERROR -> offline++
            CompanionLinkState.AUTH_LOST -> needsRepair++
            CompanionLinkState.UPDATE_REQUIRED -> updateRequired++
            CompanionLinkState.PAIRING -> pairing++
            CompanionLinkState.DISCOVERING,
            CompanionLinkState.DISCONNECTED -> unchecked++
        }
    }
    return DesktopCounts(
        total = paired.size,
        online = online,
        reconnecting = reconnecting,
        offline = offline,
        needsRepair = needsRepair,
        updateRequired = updateRequired,
        pairing = pairing,
        unchecked = unchecked,
    )
}
