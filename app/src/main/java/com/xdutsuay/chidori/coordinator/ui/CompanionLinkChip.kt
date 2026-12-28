package com.xdutsuay.chidori.coordinator.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.animation.Crossfade
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xdutsuay.chidori.R
import com.xdutsuay.chidori.computer.ComputerMotion
import com.xdutsuay.chidori.computer.rememberComputerAnimationsEnabled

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
    // Neutral states read as quiet on-surfaceVariant rather than a faint
    // outline, keeping "not checked yet" legible in both light and dark themes.
    CompanionLinkState.DISCOVERING,
    CompanionLinkState.DISCONNECTED -> MaterialTheme.colorScheme.onSurfaceVariant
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

/**
 * One TalkBack-friendly state summary for a chip or dot. Distinguishes
 * "not checked yet" from "not connected", and appends the actionable detail
 * for attention states so TalkBack never has to infer urgency from color.
 */
@Composable
internal fun linkChipDescription(
    desktopName: String,
    text: String,
    state: CompanionLinkState,
    hasProbe: Boolean = true,
    detail: String? = null,
): String {
    val base = if (!hasProbe && state == CompanionLinkState.DISCONNECTED) {
        stringResource(R.string.chidori_link_not_checked_description, desktopName)
    } else {
        stringResource(R.string.chidori_link_chip_description, desktopName, text)
    }
    val needsDetail = state == CompanionLinkState.ERROR ||
        state == CompanionLinkState.AUTH_LOST ||
        state == CompanionLinkState.UPDATE_REQUIRED
    return if (needsDetail && !detail.isNullOrBlank()) {
        stringResource(R.string.chidori_link_detail_description, base, detail)
    } else {
        base
    }
}

/**
 * Calm status dot following the project's quiet-motion convention
 * ([ComputerMotion]): CONNECTED is a steady, pulse-free dot; in-progress
 * states breathe softly at 1.6 s and stop entirely when system animations are
 * removed. [contentDescription] is optional for decorative dots inside a chip
 * that already supplies one combined description.
 */
@Composable
internal fun LinkDot(
    color: Color,
    state: CompanionLinkState? = null,
    contentDescription: String? = null,
) {
    val animationsEnabled = rememberComputerAnimationsEnabled()
    val breathe = (state == CompanionLinkState.RECONNECTING ||
        state == CompanionLinkState.PAIRING) && animationsEnabled
    val alpha = if (breathe) {
        val pulse = rememberInfiniteTransition(label = "companionLinkPulse")
        pulse.animateFloat(
            initialValue = 1f,
            targetValue = ComputerMotion.PULSE_MIN_ALPHA,
            animationSpec = infiniteRepeatable(
                animation = tween(ComputerMotion.PULSE_PERIOD_MS / 2),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "companionLinkPulseAlpha",
        ).value
    } else {
        1f
    }
    Box(
        modifier = Modifier
            .size(10.dp)
            .alpha(alpha)
            .clip(CircleShape)
            .background(color)
            .then(
                if (contentDescription != null) {
                    Modifier.semantics { this.contentDescription = contentDescription }
                } else {
                    Modifier
                },
            ),
    )
}

/**
 * Small state pill. The visual dot/text are replaced for TalkBack by one
 * description ([desktopName] + label), announced politely when the state
 * changes, so color or motion alone never carries the state.
 */
@Composable
internal fun LinkChip(
    text: String,
    color: Color,
    desktopName: String,
    modifier: Modifier = Modifier,
    state: CompanionLinkState? = null,
    hasProbe: Boolean = true,
    detail: String? = null,
) {
    val description = linkChipDescription(
        desktopName = desktopName,
        text = text,
        state = state ?: CompanionLinkState.DISCONNECTED,
        hasProbe = hasProbe,
        detail = detail,
    )
    Row(
        modifier = modifier
            .clip(MaterialTheme.shapes.small)
            .background(color.copy(alpha = 0.12f))
            .padding(horizontal = 10.dp, vertical = 4.dp)
            .clearAndSetSemantics {
                contentDescription = description
                liveRegion = LiveRegionMode.Polite
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LinkDot(color = color, state = state)
        Spacer(Modifier.width(8.dp))
        val chipMotionEnabled = rememberComputerAnimationsEnabled()
        Crossfade(
            targetState = text,
            animationSpec = if (chipMotionEnabled) {
                tween(220)
            } else {
                androidx.compose.animation.core.snap()
            },
            label = "linkChipText",
        ) { t ->
            Text(
                text = t,
                style = MaterialTheme.typography.labelMedium,
                color = color,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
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
