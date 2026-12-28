package com.xdutsuay.chidori.coordinator.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.xdutsuay.chidori.R
import com.xdutsuay.chidori.coordinator.model.PairedInstance
import com.xdutsuay.chidori.conversation.GenerationHaptics
import com.xdutsuay.chidori.storage.StoragePreferences
import com.xdutsuay.chidori.coordinator.model.PairingState
import com.xdutsuay.chidori.coordinator.model.ProtocolVersion

/**
 * One paired desktop's detail (MULTI-DESKTOP-COMPANION-PLAN §2.3, slice M3):
 * live chip, durable metadata, version compatibility, and every action scoped
 * to that desktop. The monitor/chat screens stay the existing ones; this
 * surface is only the entry point between the hub and them.
 */
@Composable
internal fun ChidoriDesktopDetailContent(
    instance: PairedInstance,
    link: CompanionLinkInfo?,
    isActive: Boolean,
    isPairing: Boolean,
    recovery: PairingRecovery = PairingRecovery(),
    nodeOffering: Boolean,
    nodeOfferSupported: Boolean,
    nowEpochMillis: Long,
    onUseForChat: () -> Unit,
    onMonitor: () -> Unit,
    onChat: () -> Unit,
    onNodeOfferingChange: (Boolean) -> Unit,
    onReconnect: () -> Unit,
    onRepair: () -> Unit,
    onUnpair: () -> Unit,
    onResumePairing: () -> Unit = {},
    onCancelPairing: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val effectivePairing = isPairing || instance.pairingState == PairingState.PAIRING_IN_PROGRESS
    val row = desktopRowState(instance, link, effectivePairing)
    val color = companionStateColor(row.state)
    val chipText = linkChipLabel(
        state = row.state,
        consecutiveFailures = link?.consecutiveFailures ?: 0,
        protocolVersion = instance.lastProtocolVersion,
        requiresRepairRecord = row.requiresRepairRecord,
        isPairing = effectivePairing,
        hasProbe = row.hasProbe,
    )
    val metadata = desktopMetadata(instance, nowEpochMillis)
    // UPDATE_REQUIRED already renders link.detail in the compatibility line above.
    val attentionState = row.state == CompanionLinkState.ERROR ||
        row.state == CompanionLinkState.AUTH_LOST

    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp).animateContentSize()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = MaterialTheme.colorScheme.primary,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Computer,
                            contentDescription = null,
                            modifier = Modifier.padding(8.dp),
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = instance.displayName,
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (isActive) {
                                Spacer(Modifier.width(8.dp))
                                Surface(
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    shape = MaterialTheme.shapes.small,
                                ) {
                                    Text(
                                        text = stringResource(R.string.chidori_active),
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                    )
                                }
                            }
                        }
                        Text(
                            text = "${instance.lastKnownHost}:${instance.lastKnownPort}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                LinkChip(
                    text = chipText,
                    color = color,
                    desktopName = instance.displayName,
                    state = row.state,
                    hasProbe = row.hasProbe,
                    detail = link?.detail,
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = protocolCompatibilityText(instance, row.state, link?.detail),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (row.state == CompanionLinkState.UPDATE_REQUIRED) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                if (!metadata.isEmpty) {
                    Spacer(Modifier.height(4.dp))
                    // The compatibility line above already carries the version.
                    DesktopMetadataText(
                        metadata = metadata.copy(protocolVersion = null),
                        maxLines = 2,
                    )
                }
                val detail = link?.detail
                if (!detail.isNullOrBlank() && attentionState) {
                    val detailDescription = stringResource(
                        R.string.chidori_link_detail_description,
                        instance.displayName,
                        detail,
                    )
                    Spacer(Modifier.height(10.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = detail,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                                .semantics {
                                    contentDescription = detailDescription
                                    liveRegion = LiveRegionMode.Polite
                                },
                        )
                    }
                }
            }
        }

        if (recovery.isAvailable) {
            Spacer(Modifier.height(16.dp))
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = stringResource(R.string.chidori_pairing_resume_title, instance.displayName),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = stringResource(R.string.chidori_pairing_resume_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (recovery.canResume) {
                            TextButton(
                                onClick = onResumePairing,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(stringResource(R.string.chidori_pairing_resume_action))
                            }
                        }
                        if (recovery.canCancel) {
                            TextButton(
                                onClick = onCancelPairing,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(stringResource(R.string.chidori_pairing_cancel_action))
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        OutlinedButton(
            onClick = onUseForChat,
            enabled = !isActive,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        ) {
            if (isActive) {
                Icon(
                    imageVector = Icons.Outlined.Check,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
            }
            Text(
                stringResource(
                    if (isActive) R.string.chidori_using_for_chat else R.string.chidori_use_for_chat
                )
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = onMonitor,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.chidori_monitor_action))
            }
            FilledTonalButton(
                onClick = onChat,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.chidori_chat_action))
            }
        }

        if (nodeOfferSupported) {
            Spacer(Modifier.height(16.dp))
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.chidori_node_offer_title),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            text = stringResource(R.string.chidori_node_offer_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    val nodeSwitchDescription = stringResource(R.string.chidori_node_offer_title)
                    Switch(
                        checked = nodeOffering,
                        onCheckedChange = onNodeOfferingChange,
                        modifier = Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .semantics { contentDescription = nodeSwitchDescription },
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            TextButton(
                onClick = onReconnect,
                enabled = row.canReconnect,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.chidori_reconnect))
            }
            TextButton(
                onClick = onRepair,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.chidori_repair))
            }
            TextButton(
                onClick = {
                    if (StoragePreferences(context).hapticOnGeneration &&
                        GenerationHaptics.isSystemHapticsEnabled(context)
                    ) GenerationHaptics.tick(context)
                    onUnpair()
                },
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.chidori_unpair))
            }
        }
    }
}

/**
 * One line about whether this app and the desktop speak the same protocol:
 * a proven mismatch is an error, a live connection names the negotiated
 * version, and anything else only repeats what the desktop last reported.
 */
@Composable
private fun protocolCompatibilityText(
    instance: PairedInstance,
    state: CompanionLinkState,
    mismatchDetail: String?,
): String = when {
    state == CompanionLinkState.UPDATE_REQUIRED ->
        mismatchDetail?.takeIf { it.isNotBlank() }
            ?: stringResource(R.string.chidori_link_update_required)
    state == CompanionLinkState.CONNECTED && instance.lastProtocolVersion != null ->
        stringResource(R.string.chidori_detail_protocol_compatible, instance.lastProtocolVersion)
    state == CompanionLinkState.CONNECTED ->
        stringResource(R.string.chidori_detail_protocol_current, ProtocolVersion.CURRENT.value)
    instance.lastProtocolVersion != null ->
        stringResource(R.string.chidori_detail_protocol_last, instance.lastProtocolVersion)
    else -> stringResource(R.string.chidori_detail_protocol_unknown)
}
