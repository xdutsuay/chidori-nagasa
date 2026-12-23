package com.xdutsuay.chidori.coordinator.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xdutsuay.chidori.R

/**
 * Shared rendering of one desktop's Companion link state (M3): the colored
 * dot/chip, its state label and the TalkBack description. Used by the hub row,
 * the aggregate header and the desktop detail so all three say the same thing.
 */

@Composable
internal fun companionStateColor(state: CompanionLinkState): Color = when (state) {
    CompanionLinkState.CONNECTED -> MaterialTheme.colorScheme.primary
    CompanionLinkState.PAIRING,
    CompanionLinkState.RECONNECTING -> MaterialTheme.colorScheme.tertiary
    CompanionLinkState.ERROR,
    CompanionLinkState.AUTH_LOST,
    CompanionLinkState.UPDATE_REQUIRED -> MaterialTheme.colorScheme.error
    CompanionLinkState.DISCOVERING,
    CompanionLinkState.DISCONNECTED -> MaterialTheme.colorScheme.outline
}

internal fun companionStateLabel(state: CompanionLinkState): Int = when (state) {
    CompanionLinkState.DISCOVERING -> R.string.chidori_link_discovering
    CompanionLinkState.DISCONNECTED -> R.string.chidori_link_disconnected
    CompanionLinkState.PAIRING -> R.string.chidori_link_pairing
    CompanionLinkState.CONNECTED -> R.string.chidori_link_connected
    CompanionLinkState.RECONNECTING -> R.string.chidori_link_reconnecting
    CompanionLinkState.ERROR -> R.string.chidori_link_error
    CompanionLinkState.AUTH_LOST -> R.string.chidori_link_auth_lost
    CompanionLinkState.UPDATE_REQUIRED -> R.string.chidori_link_update_required
}

/**
 * Chip text for one desktop: the state word plus the one extra fact that makes
 * it actionable (protocol version when connected, failure streak while
 * retrying, "not checked yet" when a row has never been probed in this
 * session). A row beyond the probe cap keeps its last-known state instead of
 * pretending to be offline.
 */
@Composable
internal fun linkChipLabel(
    state: CompanionLinkState,
    consecutiveFailures: Int = 0,
    protocolVersion: String? = null,
    requiresRepairRecord: Boolean = false,
    isPairing: Boolean = false,
    hasProbe: Boolean = true,
): String = when {
    isPairing -> stringResource(R.string.chidori_pairing_in_progress)
    requiresRepairRecord -> stringResource(R.string.chidori_status_requires_repair)
    state == CompanionLinkState.CONNECTED && !protocolVersion.isNullOrBlank() ->
        stringResource(R.string.chidori_link_connected_version, protocolVersion)
    state == CompanionLinkState.AUTH_LOST ->
        stringResource(R.string.chidori_link_repair_needed)
    state == CompanionLinkState.RECONNECTING && consecutiveFailures > 0 ->
        stringResource(R.string.chidori_link_reconnecting_attempt, consecutiveFailures)
    state == CompanionLinkState.DISCONNECTED && !hasProbe ->
        stringResource(R.string.chidori_link_not_checked)
    else -> stringResource(companionStateLabel(state))
}

@Composable
internal fun LinkDot(color: Color) {
    Spacer(
        modifier = Modifier
            .size(10.dp)
            .clip(CircleShape)
            .background(color),
    )
}

/**
 * Small state pill. The visual dot/text are replaced for TalkBack by one
 * description ([desktopName] + label), so color alone never carries the state.
 */
@Composable
internal fun LinkChip(
    text: String,
    color: Color,
    desktopName: String,
    modifier: Modifier = Modifier,
) {
    val description = stringResource(R.string.chidori_link_chip_description, desktopName, text)
    Row(
        modifier = modifier
            .clip(MaterialTheme.shapes.small)
            .background(color.copy(alpha = 0.12f))
            .padding(horizontal = 8.dp, vertical = 2.dp)
            .clearAndSetSemantics { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LinkDot(color)
        Spacer(Modifier.width(6.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** One age bucket as localized text ("just now", "5 min ago", "2 h ago"). */
@Composable
internal fun relativeAgeLabel(age: RelativeAge): String = when (age) {
    RelativeAge.JustNow -> stringResource(R.string.chidori_age_just_now)
    is RelativeAge.Minutes ->
        pluralStringResource(R.plurals.chidori_age_minutes, age.count, age.count)
    is RelativeAge.Hours ->
        pluralStringResource(R.plurals.chidori_age_hours, age.count, age.count)
    is RelativeAge.Days ->
        pluralStringResource(R.plurals.chidori_age_days, age.count, age.count)
}

/**
 * Durable metadata line: protocol version, then the freshest of
 * last-connected / last-seen. Nothing is rendered when nothing is known, so
 * an unchecked desktop stays an honest blank rather than "offline".
 */
@Composable
internal fun DesktopMetadataText(
    metadata: DesktopMetadata,
    modifier: Modifier = Modifier,
    maxLines: Int = 1,
) {
    val parts = buildList {
        metadata.protocolVersion?.let { add(stringResource(R.string.chidori_meta_protocol, it)) }
        metadata.lastConnected?.let {
            add(stringResource(R.string.chidori_meta_connected, relativeAgeLabel(it)))
        }
        metadata.lastSeen?.let {
            add(stringResource(R.string.chidori_meta_seen, relativeAgeLabel(it)))
        }
    }
    if (parts.isEmpty()) return
    Text(
        text = parts.joinToString(" · "),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}
