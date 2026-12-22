package dev.ghost.nearbyim.next

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.*
import androidx.compose.runtime.*
import dev.ghost.nearbyim.MainActivity
import dev.ghost.nearbyim.R
import dev.ghost.nearbyim.core.AttachmentBatchQueue.RetryState
import dev.ghost.nearbyim.core.AttachmentRecord

@Composable
internal fun ConversationMenu(host: MainActivity, state: NextState, peer: String,
                              onVerify: () -> Unit, onSearch: () -> Unit, beforeClear: () -> Unit) {
    val controller = host.chatController
    var expanded by remember(peer, controller) { mutableStateOf(false) }
    var confirmClear by remember(peer, controller) { mutableStateOf(false) }
    val connected = state.connectedId == peer && state.connected
    Box {
        IconButton(onClick = { expanded = true }, enabled = state.ready) {
            AppIcon(R.drawable.outline_more_vert_24, state.selectedName + " · " + t("more"))
        }
        DropdownMenu(expanded, { expanded = false }) {
            DropdownMenuItem(text = { Text(androidx.compose.ui.res.stringResource(R.string.next_search_chat)) },
                leadingIcon = { AppIcon(R.drawable.outline_search_24) },
                onClick = { expanded = false; onSearch() })
            DropdownMenuItem(text = { Text(t("verificationTitle")) },
                leadingIcon = { AppIcon(R.drawable.outline_lock_24) },
                onClick = { expanded = false; onVerify() })
            HorizontalDivider()
            if (connected && state.verification != null) {
                DropdownMenuItem(text = { Text(t("transferDiagnostics")) }, onClick = {
                    expanded = false
                    host.copyTransferDiagnostics(state.verification)
                })
            }
            if (connected && controller != null && controller.hasActiveAttachments()) {
                val token = controller.attachmentSessionToken()
                fun runBatch(action: () -> Unit) {
                    expanded = false
                    if (host.chatController === controller && controller.selectedId == peer &&
                        controller.connectedPeerId == peer && controller.attachmentSessionToken() == token) action()
                }
                DropdownMenuItem(text = { Text(t("attachmentBatchPause")) },
                    onClick = { runBatch(controller::pauseSendQueue) })
                DropdownMenuItem(text = { Text(t("attachmentBatchResume")) },
                    onClick = { runBatch(controller::resumeAttachments) })
                DropdownMenuItem(text = { Text(t("attachmentBatchCancel")) },
                    onClick = { runBatch(controller::cancelSendQueue) })
            }
            DropdownMenuItem(text = { Text(t("clearConversation")) }, onClick = {
                expanded = false
                confirmClear = true
            })
        }
    }
    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false },
        title = { Text(t("clearAndroidTitle", state.selectedName)) },
        text = { Text(t("clearHistoryWarning")) },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(t("cancel")) } },
        confirmButton = {
            TextButton(onClick = {
                confirmClear = false
                if (controller != null && host.chatController === controller &&
                    controller.selectedId == peer && host.state.selectedId == peer) {
                    beforeClear()
                    controller.clearConversation()
                }
            }) { Text(t("clearHistoryAction"), color = MaterialTheme.colorScheme.error) }
        },
    )
}

@Composable
internal fun RetryActions(host: MainActivity, peer: String, record: AttachmentRecord) {
    val canAttach = host.state.canAttach && host.state.selectedId == peer
    val controller = host.chatController ?: return
    val id = record.info.id
    val retry = controller.attachmentRetryState(peer, id)
    val label = when (retry) {
        RetryState.RETRYING -> "attachmentRetrying"
        RetryState.RETRIED -> "attachmentRetried"
        RetryState.INELIGIBLE -> "attachmentRetryIneligible"
        else -> "attachmentRetry"
    }
    val available = retry == RetryState.AVAILABLE || retry == RetryState.UNAVAILABLE
    TextButton(colors = attachmentButtonColors(record.outgoing), onClick = { host.attachmentAction(record, "retry") }, enabled = canAttach && available) {
        Text(t(label))
    }
    if (available) TextButton(colors = attachmentButtonColors(record.outgoing), onClick = { host.attachmentAction(record, "reselect") }, enabled = canAttach) {
        Text(t("attachmentReselect"))
    }
    if (controller.hasRetryableAttachmentBatch(peer, id)) {
        TextButton(colors = attachmentButtonColors(record.outgoing), onClick = { host.attachmentAction(record, "retryBatch") },
            enabled = canAttach && retry != RetryState.RETRYING) { Text(t("attachmentRetryBatch")) }
    }
}
