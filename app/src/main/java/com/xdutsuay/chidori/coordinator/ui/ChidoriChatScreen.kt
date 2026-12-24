package com.xdutsuay.chidori.coordinator.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.xdutsuay.chidori.R
import com.xdutsuay.chidori.conversation.Message as ConversationMessage
import com.xdutsuay.chidori.coordinator.model.CoordinatorConnectionState
import com.xdutsuay.chidori.coordinator.model.RemoteChatMessage
import kotlinx.coroutines.delay

/** How long the in-app copy confirmation stays visible. */
private const val COPY_CONFIRMATION_MILLIS = 2_000L

/**
 * Remote chat surface (PRD.md §6.4) — routed through the paired desktop's
 * coordinator. Bubbles reuse the on-device [Message] composable so replies
 * render like the app's on-device chat (markdown, selection, share/copy).
 *
 * TODO(unify-transports): Same class of mistake as the former CloudChat
 * screen — this is a second list/input/banner instead of a DESKTOP source
 * on ConversationFragment. Follow-up: route through Conversation, drop
 * [ConnectionBanner], extend ChatRoute + UsageRoute.DESKTOP recording.
 *
 * Streamed reply frames are coalesced in [ChidoriViewModel] (KMA-127) so
 * word-sized deltas do not each get their own bubble + action row.
 *
 * Rendered in place inside the Chidori screen like the monitor; see
 * ChidoriMonitorScreen's kdoc for why (tablet detail pane has no
 * NavController). [showBackHeader] follows the same convention.
 *
 * Messages come exclusively from the server stream — the desktop echoes the
 * user's own messages back with `from_user=true` (WIRE_CONTRACT.md), so
 * there is no local echo to reconcile or de-duplicate.
 *
 * Input stays ViewModel-controlled (not [com.xdutsuay.chidori.conversation.UserInput])
 * so a failed send keeps the draft (PRD §6.4).
 */
@Composable
fun ChidoriChatContent(
    displayName: String,
    messages: List<RemoteChatMessage>,
    connectionState: CoordinatorConnectionState,
    input: String,
    awaitingReply: Boolean,
    showBackHeader: Boolean,
    onInputChanged: (String) -> Unit,
    onSendClick: () -> Unit,
    onClose: () -> Unit,
    /** Non-zero while the socket is backing off and reconnecting. */
    reconnectAttempt: Int = 0,
    /** 401/403: the token is gone, so the banner offers Re-pair instead of retry. */
    authLost: Boolean = false,
    onRetry: () -> Unit = {},
    onRepair: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val clipboard = LocalClipboardManager.current
    var copiedMessageId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(copiedMessageId) {
        if (copiedMessageId != null) {
            delay(COPY_CONFIRMATION_MILLIS)
            copiedMessageId = null
        }
    }
    Column(modifier = modifier.imePadding()) {
        if (showBackHeader) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 16.dp),
            ) {
                IconButton(onClick = onClose) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.back),
                    )
                }
                Spacer(modifier = Modifier.width(4.dp))
                Text(displayName, style = MaterialTheme.typography.titleLarge)
            }
        }

        ConnectionBanner(
            displayName = displayName,
            connectionState = connectionState,
            reconnectAttempt = reconnectAttempt,
            authLost = authLost,
            onRetry = onRetry,
            onRepair = onRepair,
        )

        val listState = rememberLazyListState()
        val scrollTick = messages.lastOrNull()?.let { it.id to it.text.length } ?: ("" to 0)
        LaunchedEffect(messages.size, scrollTick) {
            if (messages.isNotEmpty()) listState.animateScrollToItem(messages.size - 1)
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            copiedMessageId?.let {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.chidori_chat_copied),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
            if (messages.isEmpty() && !awaitingReply) {
                Text(
                    text = stringResource(R.string.chidori_chat_empty, displayName),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(24.dp),
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 8.dp),
                ) {
                    items(messages, key = { it.id }) { remote ->
                        val msg = remember(remote) { remote.toConversationMessage() }
                        Column(modifier = Modifier.fillMaxWidth()) {
                            com.xdutsuay.chidori.conversation.Message(
                                msg = msg,
                                isUserMe = remote.fromUser,
                                // A single 48dp copy action with an in-app
                                // confirmation replaces the on-device chat
                                // bubble's rating/share action row.
                                showActions = false,
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                IconButton(
                                    onClick = {
                                        clipboard.setText(AnnotatedString(remote.text))
                                        copiedMessageId = remote.id
                                    },
                                    modifier = Modifier.size(48.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.ContentCopy,
                                        contentDescription = stringResource(R.string.chidori_chat_copy_message),
                                        modifier = Modifier.size(18.dp),
                                        tint = MaterialTheme.colorScheme.secondary,
                                    )
                                }
                            }
                        }
                    }
                    if (awaitingReply) {
                        item(key = "awaiting-reply") {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.chidori_chat_replying),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            OutlinedTextField(
                value = input,
                onValueChange = onInputChanged,
                placeholder = { Text(stringResource(R.string.chidori_chat_input_hint)) },
                modifier = Modifier.weight(1f),
                maxLines = 4,
            )
            Spacer(modifier = Modifier.width(8.dp))
            IconButton(
                onClick = onSendClick,
                enabled = input.isNotBlank() &&
                    connectionState == CoordinatorConnectionState.CONNECTED &&
                    !awaitingReply,
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.Send,
                    contentDescription = stringResource(R.string.chidori_chat_send),
                )
            }
        }
    }
}

/**
 * Always-visible provenance/status strip. Never removed while connected —
 * this is the "clearly labeled as routed through the paired desktop"
 * requirement, not just a transient connection indicator.
 */
@Composable
private fun ConnectionBanner(
    displayName: String,
    connectionState: CoordinatorConnectionState,
    reconnectAttempt: Int,
    authLost: Boolean,
    onRetry: () -> Unit,
    onRepair: () -> Unit,
) {
    when {
        // Auth loss is terminal for this token: a Retry button would lie.
        authLost || connectionState == CoordinatorConnectionState.AUTH_LOST ->
            BannerRow(
                container = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                text = stringResource(R.string.chidori_chat_auth_lost, displayName),
                actionLabel = stringResource(R.string.chidori_repair),
                onAction = onRepair,
            )

        connectionState == CoordinatorConnectionState.CONNECTED ->
            com.xdutsuay.chidori.conversation.RouteProvenanceBanner(
                text = stringResource(R.string.provenance_desktop, displayName),
                leavesDevice = true,
            )

        reconnectAttempt > 0 ->
            BannerRow(
                container = MaterialTheme.colorScheme.tertiaryContainer,
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                text = stringResource(R.string.chidori_chat_reconnecting, reconnectAttempt),
                actionLabel = stringResource(R.string.chidori_retry_now),
                onAction = onRetry,
            )

        connectionState == CoordinatorConnectionState.UNSUPPORTED_VERSION ->
            BannerRow(
                container = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                text = stringResource(R.string.chidori_chat_update_required),
            )

        connectionState == CoordinatorConnectionState.CONNECTING ->
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = stringResource(R.string.chidori_chat_connecting),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }

        else ->
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = stringResource(R.string.chidori_chat_disconnected, displayName),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
    }
}

/** One-line status strip with an optional inline action (Retry now / Re-pair). */
@Composable
private fun BannerRow(
    container: Color,
    contentColor: Color,
    text: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Surface(
        color = container,
        contentColor = contentColor,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 6.dp),
            )
            if (actionLabel != null && onAction != null) {
                TextButton(
                    onClick = onAction,
                    colors = ButtonDefaults.textButtonColors(contentColor = contentColor),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(actionLabel)
                }
            }
        }
    }
}

private fun RemoteChatMessage.toConversationMessage(): ConversationMessage = ConversationMessage(
    author = if (fromUser) "User" else "Assistant",
    content = text,
    timestamp = sentAtEpochMillis,
    // Wire ids are strings; conversation.Message keys on Long. Stable for a
    // session as long as the desktop reuses the same id per message.
    id = id.hashCode().toLong(),
)
