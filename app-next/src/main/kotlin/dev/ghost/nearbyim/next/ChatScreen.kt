package dev.ghost.nearbyim.next

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ghost.nearbyim.*
import dev.ghost.nearbyim.R
import dev.ghost.nearbyim.core.*
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ChatScreen(
    state: NextState,
    host: MainActivity,
    modifier: Modifier = Modifier,
    showBack: Boolean,
    onBack: () -> Unit,
    meshDeviceCount: Int? = null,
    onOpenPrivateDevices: (() -> Unit)? = null,
    onVerifyIdentity: () -> Unit = {},
    listState: LazyListState = rememberLazyListState(),
    onForward: (ChatStore.Conversation, String) -> Unit = host::forwardText,
) {
    val peer = state.selectedId ?: return
    var attachments by remember { mutableStateOf(false) }
    var reply by rememberSaveable(peer) { mutableStateOf<String?>(null) }
    var submittedReply by rememberSaveable(peer) { mutableStateOf<String?>(null) }
    var forwarding by rememberSaveable(peer) { mutableStateOf<String?>(null) }
    LaunchedEffect(state.draft) {
        if (state.draft.isEmpty() && submittedReply != null) {
            if (reply == submittedReply) reply = null
            submittedReply = null
        }
    }
    var editor by remember(peer) { mutableStateOf(TextFieldValue(state.draft, TextRange(state.draft.length))) }
    // Controller save/load changes replace text; ordinary selection changes stay local.
    if (editor.text != state.draft) editor = TextFieldValue(state.draft, TextRange(editor.selection.end.coerceAtMost(state.draft.length)))
    fun editFromPicker(value: TextFieldValue) {
        if (host.state.selectedId != peer || host.state.draftLoading) return
        host.editDraft(value.text)
        if (host.state.draft == value.text) editor = value
    }
    val bodyBounds = remember(peer) { mutableStateMapOf<String, Rect>() }
    var viewport by remember(peer) { mutableStateOf(Rect.Zero) }
    val scope = rememberCoroutineScope()
    val showLatest by remember(listState) { derivedStateOf { listState.firstVisibleItemIndex > 3 } }
    val messages = remember(state.messages) { state.messages.asReversed() }
    val calendar = rememberChatCalendar()
    val days = remember(messages, calendar.zone) { messages.map { calendar.day(it.time) } }
    val messagesByKey = remember(messages) { messages.associateBy { it.timelineKey } }
    val newest = messages.firstOrNull()?.timelineKey
    var knownNewest by remember(peer) { mutableStateOf(newest) }
    LaunchedEffect(newest) {
        if (newest != knownNewest && !listState.isScrollInProgress && listState.firstVisibleItemIndex < 2)
            listState.animateScrollToItem(0)
        knownNewest = newest
    }
    DisposableEffect(peer) { onDispose { host.visibleMessages(null, emptyList()) } }
    LaunchedEffect(peer, state.ready, messagesByKey) {
        if (!state.ready) {
            host.visibleMessages(null, emptyList())
            return@LaunchedEffect
        }
        snapshotFlow {
            listState.layoutInfo.visibleItemsInfo.mapNotNull { item ->
                val key = item.key as? String ?: return@mapNotNull null
                val message = messagesByKey[key] ?: return@mapNotNull null
                val bounds = bodyBounds[key] ?: return@mapNotNull null
                if (message.outgoing || !ReadVisibility.visible(
                        (bounds.top - viewport.top).toDouble(), bounds.height.toDouble(), viewport.height.toDouble())) null else message.id
            }
        }.collect { host.visibleMessages(peer, it) }
    }
    ChatComposerDock(modifier.fillMaxHeight().testTag("chat-root"), peer,
        onPick = { editFromPicker(insertEmoji(editor, it)) },
        canBackspace = state.ready && !state.draftLoading && editor.selection.max > 0,
        onBackspace = { editFromPicker(deletePreviousCharacter(editor)) }) { dock ->
        LaunchedEffect(reply) {
            if (reply != null && state.ready && !state.draftLoading) dock.focusRequester.requestFocus()
        }
        Column(Modifier.fillMaxSize()) {
            TopAppBar(
                modifier = Modifier.testTag("chat-header"),
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        DeviceAvatar(host.avatarRoot(peer), state.selectedName, Modifier.size(36.dp))
                        Column {
                            Text(state.selectedName, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.titleMedium)
                            Text(if (state.encrypted) t("encryptionActive") + " · " + t(if (state.verification?.verified == true) "identityVerified" else "identityUnverified")
                                else t("localHistoryDisconnected"), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                },
                navigationIcon = { if (showBack) IconButton(onClick = onBack) { AppIcon(R.drawable.outline_arrow_back_24, t("backToChats")) } },
                actions = {
                    if (onOpenPrivateDevices != null) {
                        NetworkStatusButton(state, meshDeviceCount, onOpenPrivateDevices, peerId = peer)
                    }
                    IconButton(onClick = {
                        dock.dismiss()
                        onVerifyIdentity()
                    }) { AppIcon(R.drawable.outline_lock_24, t("verificationTitle")) }
                },
            )
            val connectedHere = state.connected && state.connectedId == peer
            val remembered = state.trusted.firstOrNull { it.id == peer }
            if (!connectedHere && !state.canSend) Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(when {
                        state.sendingAfterConnect -> stringResource(R.string.next_private_queued_draft)
                        state.connectingSelected -> state.status
                        state.waitingForIdleSession -> stringResource(R.string.next_private_busy)
                        state.canConnectOnSend && !state.privateRetryPaused -> stringResource(R.string.next_private_finding)
                        state.privateRetryPaused && state.status.isNotEmpty() -> state.status
                        else -> t("draftRetainedHint")
                    }, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    when {
                        state.sendingAfterConnect -> TextButton(onClick = host::cancelDeferredSend) { Text(t("cancel")) }
                        state.connectingSelected -> TextButton(onClick = host::disconnect) { Text(t("cancel")) }
                        (!state.canConnectOnSend || state.privateRetryPaused) && remembered != null ->
                            TextButton(onClick = { host.reconnect(peer) }, enabled = state.ready && state.canSwitchPrivateSession) { Text(t("reconnect")) }
                    }
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth().testTag("chat-messages")) {
                if (messages.isEmpty()) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    EmptyState(R.drawable.outline_chat_bubble_24, t("noMessageTitle"), t("firstMessageHint"))
                }
                LazyColumn(state = listState, reverseLayout = true, modifier = Modifier.fillMaxSize()
                    .onGloballyPositioned { viewport = it.boundsInWindow() },
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    itemsIndexed(messages, key = { _, message -> message.timelineKey }) { index, message ->
                        val key = message.timelineKey
                        Column {
                            val day = days[index]
                            if (day != null && day != days.getOrNull(index + 1)) {
                                ChatDayHeading(message.time, day, calendar.today)
                            }
                            val preview = if (message.attachment == null) quotePreview(message.text) else ""
                            val actions = TextMessageOptions(
                                reply = if (preview.isNotBlank()) ({ reply = preview }) else null,
                                forward = { forwarding = message.text },
                                delete = if (state.ready) ({ host.deleteText(peer, message) }) else null,
                                emojiReply = if (preview.isNotBlank() && state.canSend && !state.sendingAfterConnect)
                                    ({ emoji -> host.sendEmojiReply(peer, preview, emoji) }) else null,
                            )
                            MessageBubble(message, host, peer, state.canAttach, actions) { bounds ->
                                if (!message.outgoing) {
                                    if (bounds == null) bodyBounds.remove(key) else bodyBounds[key] = bounds
                                }
                            }
                        }
                    }
                }
                if (showLatest) SmallFloatingActionButton(
                    onClick = { scope.launch { listState.animateScrollToItem(0) } },
                    modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
                ) { AppIcon(R.drawable.outline_keyboard_arrow_down_24, t("newMessages")) }
            }
            if (state.draftLoading) TextButton(onClick = host::retryDraft) { Text(t("draftLoadRetry")) }
            reply?.let { quote ->
                Box(Modifier.padding(horizontal = 12.dp)) { ReplyPreview(quote) { reply = null } }
            }
            val body = remember(state.draft, reply) { quotedText(reply, state.draft) }
            val overLimit = remember(body, state.textLimit) { TextLimits.draftBytes(body) > state.textLimit }
            if (overLimit)
                Text(t("messageTooLong"), Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            Row(Modifier.fillMaxWidth().testTag("chat-composer").padding(horizontal = 8.dp, vertical = 10.dp), verticalAlignment = Alignment.Bottom) {
                val scheme = MaterialTheme.colorScheme
                TextField(editor, { value ->
                    editor = value
                    if (value.text != state.draft) host.editDraft(value.text)
                }, modifier = Modifier.weight(1f).focusRequester(dock.focusRequester).onFocusChanged {
                    if (it.isFocused) dock.composerFocused()
                },
                    shape = RoundedCornerShape(28.dp), placeholder = { Text(t("androidComposer")) },
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = scheme.surfaceContainerHigh,
                        unfocusedContainerColor = scheme.surfaceContainer,
                        disabledContainerColor = scheme.surfaceContainer,
                        errorContainerColor = scheme.surfaceContainer,
                        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                        disabledIndicatorColor = Color.Transparent, errorIndicatorColor = Color.Transparent,
                    ),
                    leadingIcon = { ComposerEmojiButton(dock, enabled = state.ready && !state.draftLoading) },
                    trailingIcon = {
                        Box {
                            IconButton(onClick = { attachments = true }, enabled = state.canAttach && state.ready) {
                                AppIcon(R.drawable.outline_attach_file_24, t("attachments"))
                            }
                            DropdownMenu(expanded = attachments, onDismissRequest = { attachments = false }) {
                                DropdownMenuItem(text = { Text(t("sendPhoto")) }, leadingIcon = { AppIcon(R.drawable.outline_photo_24) },
                                    onClick = { attachments = false; host.pickAttachments(true) })
                                DropdownMenuItem(text = { Text(t("sendFile")) }, leadingIcon = { AppIcon(R.drawable.outline_attach_file_24) },
                                    onClick = { attachments = false; host.pickAttachments(false) })
                            }
                        }
                    },
                    enabled = state.ready && !state.draftLoading, minLines = 1, maxLines = 5,
                    isError = overLimit)
                FilledIconButton(onClick = { if (host.sendText(reply)) submittedReply = reply },
                    modifier = Modifier.padding(start = 8.dp, bottom = 4.dp),
                    enabled = state.draft.isNotBlank() && !state.sendingAfterConnect && canSubmitText(body, state.textLimit,
                        state.canSend || state.canConnectOnSend, state.draftLoading)) {
                    if (state.saving) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    else AppIcon(R.drawable.outline_send_24, t("send"))
                }
            }
        }
    }
    forwarding?.let { text ->
        ForwardTextDialog(state.conversations, onDismiss = { forwarding = null }) {
            forwarding = null
            onForward(it, text)
        }
    }
}

@Composable
private fun MessageBubble(message: ChatStore.Message, host: MainActivity, peer: String, canAttach: Boolean,
                          actions: TextMessageOptions, bodyPosition: (Rect?) -> Unit) {
    val context = LocalContext.current
    val record = message.attachment
    val finished = record?.state == "received" || record?.state == "delivered"
    val previewPhoto = finished && record?.info?.isPreviewablePhoto() == true
    val timestamp = remember(context, message.time) { AndroidText.date(context, message.time, "jm") }
    val trackBody = if (message.outgoing) Modifier else {
        DisposableEffect(message.timelineKey, previewPhoto) { onDispose { bodyPosition(null) } }
        Modifier.onGloballyPositioned { coordinates ->
            val position = coordinates.positionInWindow()
            bodyPosition(Rect(position, Size(coordinates.size.width.toFloat(), coordinates.size.height.toFloat())))
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val bubbleCap = minOf(520.dp, maxWidth * .88f)
        val alignment = if (message.outgoing) Alignment.End else Alignment.Start
        val bubble = Modifier.widthIn(max = bubbleCap).testTag("bubble-${message.id}")
        Column(Modifier.fillMaxWidth(), horizontalAlignment = alignment) {
            if (previewPhoto) {
                var thumbnail by remember(peer, message.timelineKey) { mutableStateOf<Bitmap?>(null) }
                var photoMenu by remember { mutableStateOf(false) }
                val source = host.chatController
                if (thumbnail == null && source != null) {
                    DisposableEffect(source, peer, message.timelineKey) {
                        val subscription = host.bindAttachmentThumbnail(peer, record) { thumbnail = it }
                        onDispose { subscription.close() }
                    }
                }
                Box(bubble) {
                    AttachmentPhotoPreview(thumbnail, record.info.name, if (thumbnail != null) trackBody else Modifier, timestamp,
                        message.state.takeIf { message.outgoing }, onLongPress = { photoMenu = true },
                        onMore = { photoMenu = true }) {
                        host.openAttachment(record)
                    }
                    AttachmentActionsMenu(photoMenu, { photoMenu = false }, record, host, includeOpen = true)
                }
            } else {
                val shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp,
                    bottomStart = if (message.outgoing) 20.dp else 5.dp, bottomEnd = if (message.outgoing) 5.dp else 20.dp)
                Surface(
                    shape = shape,
                    color = if (message.outgoing) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = bubble,
                ) {
                    if (record == null) TextMessageActions(message.text, shape, options = actions) {
                        QuotedMessageText(message.text, trackBody.padding(horizontal = 16.dp, vertical = 12.dp))
                    } else Column(Modifier.width(bubbleCap).padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        AttachmentContent(record, host, peer, canAttach)
                    }
                }
                Row(Modifier.padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(timestamp, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (message.outgoing && record == null) ReceiptMark(message.state)
                    if (message.outgoing && record?.info?.isPreviewablePhoto() == true && finished) ReceiptMark(message.state)
                }
            }
        }
    }
}

@Composable
private fun ReceiptMark(state: String, onPhoto: Boolean = false) {
    val receipt = MessageReceipt.of(state)
    val label = t(receipt.textKey())
    val color = if (receipt == MessageReceipt.READ) Color(0xFF66CCFF) else if (onPhoto) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
    val glow = androidx.compose.foundation.isSystemInDarkTheme() && receipt == MessageReceipt.READ
    Canvas(Modifier.size(20.dp, 16.dp).semantics { contentDescription = label }) {
        val sx = size.width / 20; val sy = size.height / 16
        fun paintReceipt(width: Float, opacity: Float) {
        receipt.draw(object : MessageReceipt.Ink {
            override fun line(x1: Float, y1: Float, x2: Float, y2: Float) {
                drawLine(color.copy(alpha = opacity), Offset(x1*sx, y1*sy), Offset(x2*sx, y2*sy), width.dp.toPx(), StrokeCap.Round)
            }
            override fun circle(x: Float, y: Float, radius: Float) {
                drawCircle(color.copy(alpha = opacity), radius*sx, Offset(x*sx, y*sy), style = Stroke(width.dp.toPx()))
            }
        })
        }
        // Match the original native drawable's subtle dark-mode halo.
        if (glow) {
            paintReceipt(4.5f, .08f)
            paintReceipt(3f, .14f)
        }
        paintReceipt(1.5f, 1f)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AttachmentContent(record: AttachmentRecord, host: MainActivity, peer: String, canAttach: Boolean) {
    val finished = record.state == "received" || record.state == "delivered"
    val photo = record.info.isPreviewablePhoto()
    var expanded by remember(record.info.id) { mutableStateOf(false) }
    val openMenu = remember { { expanded = true } }
    val actionLabel = stringResource(R.string.next_message_actions)
    Box {
        Row(Modifier.messageLongPress(actionLabel, openMenu),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            AppIcon(if (photo) R.drawable.outline_photo_24 else R.drawable.outline_description_24)
            Column(Modifier.weight(1f)) {
                Text(AttachmentInfo.displayName(record.info.name), style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(android.text.format.Formatter.formatShortFileSize(LocalContext.current, record.info.size), style = MaterialTheme.typography.bodySmall)
            }
        }
        if (!finished) AttachmentActionsMenu(expanded, { expanded = false }, record, host)
    }
    Text(t(record.stateKey()), style = MaterialTheme.typography.labelMedium)
    if (!finished) LiveTransferMeasurements(record, peer, host.chatController)
    val route = host.attachmentRoute(record)
    if (route.isNotEmpty()) Text(route, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

    if (finished) {
        if (record.info.canOpenExternally()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { host.openAttachment(record) }) { Text(t("attachmentOpen")) }
                Box {
                    IconButton(onClick = openMenu) { AppIcon(R.drawable.outline_more_vert_24, t("more")) }
                    AttachmentActionsMenu(expanded, { expanded = false }, record, host)
                }
            }
        } else {
            Box {
                TextButton(onClick = { host.saveAttachment(record) }) { Text(t("attachmentSaveAs")) }
                AttachmentActionsMenu(expanded, { expanded = false }, record, host)
            }
        }
        return
    }

    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (!record.outgoing && record.state == "offered") {
            TextButton(onClick = { host.attachmentAction(record, "accept") }, enabled = canAttach) { Text(t("attachmentAccept")) }
            TextButton(onClick = { host.attachmentAction(record, "reject") }, enabled = canAttach) { Text(t("attachmentReject")) }
        } else if (record.resumable()) {
            TextButton(onClick = { host.attachmentAction(record, "resume") }, enabled = canAttach) { Text(t("attachmentResume")) }
        } else if (record.info.version == 2 && record.state == "failed" && record.outgoing) {
            TextButton(onClick = { host.attachmentAction(record, "retry") }, enabled = canAttach) { Text(t("attachmentRetry")) }
        } else if (record.info.version == 2 && record.active() && record.state != "offered") {
            TextButton(onClick = { host.attachmentAction(record, "pause") }, enabled = canAttach) { Text(t("attachmentPause")) }
        }
        if (record.active() || record.resumable()) TextButton(onClick = { host.attachmentAction(record, "cancel") }, enabled = canAttach) { Text(t("cancel")) }
    }
}

@Composable
internal fun AttachmentPhotoPreview(
    bitmap: Bitmap?,
    name: String,
    modifier: Modifier = Modifier,
    timestamp: String? = null,
    receipt: String? = null,
    onLongPress: (() -> Unit)? = null,
    onMore: (() -> Unit)? = null,
    onOpen: () -> Unit,
) {
    val image = remember(bitmap) { bitmap?.asImageBitmap() }
    val description = t("attachmentPhotoPreview", AttachmentInfo.displayName(name))
    BoxWithConstraints {
        val width = minOf(maxWidth, 288.dp)
        Box(modifier.size(width, width * .75f).clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .semantics { contentDescription = description }
            .combinedClickable(onClickLabel = t("attachmentOpen"),
                onLongClickLabel = stringResource(R.string.next_message_actions), onClick = onOpen,
                onLongClick = onLongPress)) {
            if (image != null) {
                Image(bitmap = image, contentDescription = null, contentScale = ContentScale.Crop,
                    modifier = Modifier.matchParentSize())
            } else {
                Column(Modifier.align(Alignment.Center).padding(horizontal = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    AppIcon(R.drawable.outline_photo_24)
                    Text(AttachmentInfo.displayName(name), style = MaterialTheme.typography.bodySmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = onOpen) { Text(t("attachmentOpen")) }
                        if (onMore != null) IconButton(onClick = onMore) {
                            AppIcon(R.drawable.outline_more_vert_24, t("more"))
                        }
                    }
                }
            }
            if (timestamp != null) {
                if (image != null) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(42.dp)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .8f)))))
                Row(Modifier.align(Alignment.BottomEnd).padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(timestamp, style = MaterialTheme.typography.labelSmall,
                        color = if (image != null) Color.White else MaterialTheme.colorScheme.onSurfaceVariant)
                    if (receipt != null) ReceiptMark(receipt, onPhoto = image != null)
                }
            }
        }
    }
}

@Composable
private fun AttachmentActionsMenu(expanded: Boolean, onDismiss: () -> Unit, record: AttachmentRecord,
                                  host: MainActivity, includeOpen: Boolean = false) {
    val complete = record.state == "received" || record.state == "delivered"
    val context = LocalContext.current
    val name = AttachmentInfo.displayName(record.info.name)
    val label = stringResource(R.string.next_copy_filename)
    val route = host.attachmentRoute(record)
    MessageActionMenu(expanded, onDismiss) {
        if (route.isNotEmpty()) Text(route, Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        if (includeOpen) MessageActionItem(t("attachmentOpen"), R.drawable.outline_description_24) {
            onDismiss()
            host.openAttachment(record)
        }
        MessageActionItem(label, R.drawable.outline_content_copy_24) {
            onDismiss()
            copySensitiveText(context, label, name)
        }
        if (complete) MessageActionItem(t("attachmentSaveAs"), R.drawable.outline_file_download_24) {
            onDismiss()
            host.saveAttachment(record)
        }
    }
}
