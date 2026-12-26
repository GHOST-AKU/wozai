@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
    var changing by remember(peer) { mutableStateOf<ChatStore.Message?>(null) }
    var recalling by remember(peer) { mutableStateOf(false) }
    changing?.let { original ->
        val quote = splitQuote(original.text)
        var replacement by remember(original.id) { mutableStateOf(quote?.second ?: original.text) }
        val body = quotedText(quote?.first, replacement)
        val action = stringResource(if (recalling) R.string.next_recall else R.string.next_edit)
        DetailSheet(action, { changing = null }) {
            Text(original.text, maxLines = 3, overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (recalling) Text(stringResource(R.string.next_recall_prompt))
            else OutlinedTextField(replacement, { replacement = it }, minLines = 3, maxLines = 8,
                modifier = Modifier.fillMaxWidth(), label = { Text(action) },
                supportingText = { Text("${TextLimits.utf8Bytes(body)} / ${state.textLimit} B") },
                isError = !TextLimits.canSend(body, state.textLimit))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { changing = null }) { Text(t("cancel")) }
                Button(enabled = state.canMutate && (recalling || replacement.isNotBlank() &&
                    body != original.text && TextLimits.canSend(body, state.textLimit)), onClick = {
                    if (host.chatController?.changeText(peer, original.id, if (recalling) null else body) == true)
                        changing = null
                }) { Text(action) }
            }
        }
    }
    var attachments by remember { mutableStateOf(false) }
    var media by remember(peer) { mutableStateOf<String?>(null) }
    media?.let { kind ->
        GeneratedAttachment(host, peer, kind) { media = null }
    }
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
    var jump by remember(peer) { mutableStateOf<String?>(null) }
    LaunchedEffect(host.searchTarget, peer, state.messages.isEmpty()) {
        val target = host.searchTarget ?: return@LaunchedEffect
        if (target.first == peer && !state.loadingHistory && state.messages.isNotEmpty()) {
            jump = target.second
            host.searchTarget = null
        }
    }
    var searching by rememberSaveable(peer) { mutableStateOf(false) }
    if (searching) {
        var query by rememberSaveable(peer) { mutableStateOf("") }
        ModalBottomSheet(onDismissRequest = { searching = false }) {
            Column(Modifier.fillMaxWidth().fillMaxHeight(.85f).imePadding()) {
                OutlinedTextField(query, { query = it }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    label = { Text(stringResource(R.string.next_search_chat)) },
                    leadingIcon = { AppIcon(R.drawable.outline_search_24) })
                if (query.isNotBlank()) HistoryResults(host, query.trim(), peer, state) { _, key ->
                    searching = false
                    jump = key
                }
            }
        }
    }
    var highlight by remember(peer) { mutableStateOf<String?>(null) }
    var reference by rememberSaveable(peer) { mutableStateOf<String?>(null) }
    val timeline = remember(state.messages) { privateTimeline(state.messages) }
    val messages = timeline.messages.asReversed()
    val calendar = rememberChatCalendar()
    val days = remember(messages, calendar.zone) { messages.map { calendar.day(it.time) } }
    val messagesByKey = remember(messages) { messages.associateBy { it.timelineKey } }
    LaunchedEffect(jump, messages, state.loadingHistory, state.hasOlder) {
        val target = jump ?: return@LaunchedEffect
        val index = messages.indexOfFirst { it.timelineKey == target }
        if (index >= 0) {
            listState.scrollToItem(index)
            highlight = target
            jump = null
        } else if (target.isNotEmpty() && state.hasOlder) {
            if (!state.loadingHistory) host.chatController?.loadOlderMessages(peer)
        } else {
            host.showNotice(host.getString(R.string.next_missing_original))
            jump = null
        }
    }
    LaunchedEffect(highlight) {
        if (highlight != null) {
            kotlinx.coroutines.delay(1400)
            highlight = null
        }
    }
    val newest = messages.firstOrNull()?.timelineKey
    var knownNewest by remember(peer) { mutableStateOf(newest) }
    LaunchedEffect(newest) {
        if (newest != knownNewest && !listState.isScrollInProgress && listState.firstVisibleItemIndex < 2)
            listState.animateScrollToItem(0)
        knownNewest = newest
    }
    DisposableEffect(peer) { onDispose { host.visibleMessages(null, emptyList()) } }
    LaunchedEffect(peer, state.ready, timeline, searching) {
        if (!state.ready || searching) {
            host.visibleMessages(null, emptyList())
            return@LaunchedEffect
        }
        fun visible(bounds: Rect?) = bounds != null && ReadVisibility.visible(
            (bounds.top - viewport.top).toDouble(), bounds.height.toDouble(), viewport.height.toDouble())
        snapshotFlow {
            buildList {
                for (item in listState.layoutInfo.visibleItemsInfo) {
                    val key = item.key as? String ?: continue
                    val message = messagesByKey[key] ?: continue
                    if (!message.outgoing && visible(bodyBounds[key])) add(message.id)
                }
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
                    ConversationMenu(host, state, peer,
                        onVerify = { dock.dismiss(); onVerifyIdentity() },
                        onSearch = { dock.dismiss(); searching = true }) {
                        reply = null
                        forwarding = null
                        host.cancelDeferredSend()
                    }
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
                        Column(Modifier.background(if (highlight == key)
                            MaterialTheme.colorScheme.primary.copy(alpha = .12f) else androidx.compose.ui.graphics.Color.Transparent)) {
                            val day = days[index]
                            if (day != null && day != days.getOrNull(index + 1)) {
                                ChatDayHeading(message.time, day, calendar.today)
                            }
                            val preview = if (message.attachment == null) quotePreview(message.text) else ""
                            val mutable = state.canMutate && message.outgoing && message.attachment == null &&
                                !message.queued && !message.recalled && message.state in listOf("delivered", "read")
                            val actions = TextMessageOptions(
                                edit = if (mutable) ({ recalling = false; changing = message }) else null,
                                recall = if (mutable) ({ recalling = true; changing = message }) else null,
                                reply = if (preview.isNotBlank()) ({
                                    reference = (if (message.outgoing) "s" else "p") + message.id
                                    reply = preview
                                }) else null,
                                jump = message.replyKey?.let { target -> { jump = target } },
                                selectedEmoji = message.myReaction,
                                forward = { forwarding = message.text },
                                delete = if (state.ready) ({ host.deleteText(peer, message) }) else null,
                                emojiReply = if (preview.isNotBlank() && state.canReact && !message.queued &&
                                    (!message.outgoing || message.state in listOf("delivered", "read")) && !state.sendingAfterConnect)
                                    ({ emoji -> host.sendEmojiReply(peer, message, emoji) }) else null,
                            )
                            val stamps = timeline.stamps(key)
                            MessageBubble(message, host, peer, state.canAttach, actions, stamps) { bounds ->
                                if (!message.outgoing) {
                                    if (bounds == null) bodyBounds.remove(key) else bodyBounds[key] = bounds
                                }
                            }
                        }
                    }
                    if (state.hasOlder) item(key = "older-history") {
                        TextButton(onClick = { host.chatController?.loadOlderMessages(peer) },
                            enabled = !state.loadingHistory, modifier = Modifier.fillMaxWidth()) {
                            Text(if (state.loadingHistory) t("loading") else stringResource(R.string.next_older))
                        }
                    }
                }
                if (showLatest) SmallFloatingActionButton(
                    onClick = { scope.launch { listState.animateScrollToItem(0) } },
                    modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
                ) { AppIcon(R.drawable.outline_keyboard_arrow_down_24, t("newMessages")) }
            }
            host.shared?.takeIf { it.recipient == peer }?.let { share ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(t("attachmentSelectionCount", share.files.size), Modifier.weight(1f))
                    TextButton(onClick = { host.reviewShare(peer) }, enabled = state.canAttach) {
                        Text(stringResource(R.string.next_review_shared))
                    }
                    TextButton(onClick = host::cancelShare) { Text(t("cancel")) }
                }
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
                                DropdownMenuItem(text = { Text(stringResource(R.string.next_voice)) },
                                    leadingIcon = { AppIcon(R.drawable.voice_mic) },
                                    onClick = { attachments = false; media = "voice" })
                                DropdownMenuItem(text = { Text(stringResource(R.string.next_folder)) },
                                    leadingIcon = { AppIcon(R.drawable.send_folder) },
                                    onClick = { attachments = false; media = "folder" })
                                DropdownMenuItem(text = { Text(t("sendPhoto")) }, leadingIcon = { AppIcon(R.drawable.outline_photo_24) },
                                    onClick = { attachments = false; host.pickAttachments(true) })
                                DropdownMenuItem(text = { Text(t("sendFile")) }, leadingIcon = { AppIcon(R.drawable.outline_attach_file_24) },
                                    onClick = { attachments = false; host.pickAttachments(false) })
                            }
                        }
                    },
                    enabled = state.ready && !state.draftLoading, minLines = 1, maxLines = 5,
                    isError = overLimit)
                FilledIconButton(colors = sendButtonColors(), onClick = { if (host.sendText(reply, reference.takeIf { reply != null })) submittedReply = reply },
                    modifier = Modifier.padding(start = 8.dp, bottom = 4.dp),
                    enabled = state.draft.isNotBlank() && !state.sendingAfterConnect && canSubmitText(body, state.textLimit,
                        state.canSend || state.canConnectOnSend, state.draftLoading)) {
                    if (state.saving) LoadingIndicator(Modifier.size(20.dp), color = LocalContentColor.current)
                    else AppIcon(R.drawable.outline_send_24, t("send"))
                }
            }
        }
    }
    forwarding?.let { text ->
        ForwardTextDialog(state.conversations, onDismiss = { forwarding = null }, preview = text) {
            forwarding = null
            onForward(it, text)
        }
    }
}

@Composable
private fun MessageBubble(message: ChatStore.Message, host: MainActivity, peer: String, canAttach: Boolean,
                          actions: TextMessageOptions, stamps: List<ReactionStamp>,
                          bodyPosition: (Rect?) -> Unit) {
    val context = LocalContext.current
    val record = message.attachment
    val finished = record?.state == "received" || record?.state == "delivered"
    val previewPhoto = finished && record?.info?.isPreviewablePhoto() == true
    val timestamp = remember(context, message.time) { AndroidText.date(context, message.time, "jm") }
    var folded by remember(message.timelineKey) { mutableStateOf(false) }
    val trackBody = if (message.outgoing || folded) Modifier else {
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
                    AttachmentActionsMenu(photoMenu, { photoMenu = false }, record, host, peer, includeOpen = true)
                }
            } else {
                val shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp,
                    bottomStart = if (message.outgoing) 20.dp else 5.dp, bottomEnd = if (message.outgoing) 5.dp else 20.dp)
                ReactionBubble(message.outgoing, stamps) {
                    Surface(
                        shape = shape,
                        color = if (message.outgoing) accentFill else MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = if (message.outgoing) accentFill.contrastingInk() else MaterialTheme.colorScheme.onSurface,
                        modifier = bubble,
                    ) {
                        if (message.recalled) Text(stringResource(R.string.next_recalled),
                            trackBody.padding(horizontal = 16.dp, vertical = 12.dp), style = MaterialTheme.typography.bodyMedium)
                        else if (record == null) TextMessageActions(message.text, shape, options = actions) {
                            QuotedMessageText(message.text, trackBody.padding(horizontal = 16.dp, vertical = 12.dp),
                                actions.jump) { folded = it }
                        } else Column(Modifier.width(bubbleCap).padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            AttachmentContent(record, host, peer, canAttach)
                        }
                    }
                }
                Row(Modifier.padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(timestamp, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (message.edited && !message.recalled)
                        Text(stringResource(R.string.next_edited), style = MaterialTheme.typography.labelSmall)
                    if (message.queued) Text(stringResource(R.string.next_queued), style = MaterialTheme.typography.labelSmall)
                    else if (message.outgoing && record == null && !message.edited) ReceiptMark(message.state)
                    if (message.outgoing && record?.info?.isPreviewablePhoto() == true && finished) ReceiptMark(message.state)
                }
            }
            if (finished) AttachmentSaveStatus(host, peer, record)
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
    if (record.info.isVoiceMessage && finished) {
        VoicePlayer(host, peer, record)
    }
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
        if (!finished) AttachmentActionsMenu(expanded, { expanded = false }, record, host, peer)
    }
    Text(t(record.stateKey()), style = MaterialTheme.typography.labelMedium)
    if (!finished) LiveTransferMeasurements(record, peer, host.chatController, onAccent = record.outgoing)
    val route = host.attachmentRoute(record)
    if (route.isNotEmpty()) Text(route, style = MaterialTheme.typography.labelSmall,
        color = if (record.outgoing) LocalContentColor.current else MaterialTheme.colorScheme.onSurfaceVariant)

    if (finished) {
        if (record.info.canOpenExternally()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                TextButton(colors = attachmentButtonColors(record.outgoing), onClick = { host.openAttachment(record) }) { Text(t("attachmentOpen")) }
                Box {
                    IconButton(onClick = openMenu) { AppIcon(R.drawable.outline_more_vert_24, t("more")) }
                    AttachmentActionsMenu(expanded, { expanded = false }, record, host, peer)
                }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = openMenu) { AppIcon(R.drawable.outline_more_vert_24, t("more")) }
                TextButton(colors = attachmentButtonColors(record.outgoing), onClick = { host.saveAttachment(record) }) { Text(t("attachmentSaveAs")) }
                AttachmentActionsMenu(expanded, { expanded = false }, record, host, peer)
            }
        }
        return
    }

    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (!record.outgoing && record.state == "offered") {
            TextButton(colors = attachmentButtonColors(record.outgoing), onClick = { host.attachmentAction(record, "accept") }, enabled = canAttach) { Text(t("attachmentAccept")) }
            TextButton(colors = attachmentButtonColors(record.outgoing), onClick = { host.attachmentAction(record, "reject") }, enabled = canAttach) { Text(t("attachmentReject")) }
        } else if (record.resumable()) {
            TextButton(colors = attachmentButtonColors(record.outgoing), onClick = { host.attachmentAction(record, "resume") }, enabled = canAttach) { Text(t("attachmentResume")) }
        } else if (record.info.version == 2 && record.state == "failed" && record.outgoing) {
            RetryActions(host, peer, record)
        } else if (record.info.version == 2 && record.active() && record.state != "offered") {
            TextButton(colors = attachmentButtonColors(record.outgoing), onClick = { host.attachmentAction(record, "pause") }, enabled = canAttach) { Text(t("attachmentPause")) }
        }
        if (record.active() || record.resumable()) TextButton(colors = attachmentButtonColors(record.outgoing), onClick = { host.attachmentAction(record, "cancel") }, enabled = canAttach) { Text(t("cancel")) }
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
                                  host: MainActivity, peer: String, includeOpen: Boolean = false) {
    val complete = record.state == "received" || record.state == "delivered"
    val context = LocalContext.current
    val name = AttachmentInfo.displayName(record.info.name)
    val label = stringResource(R.string.next_copy_filename)
    val route = host.attachmentRoute(record)
    var details by remember(peer, record.info.id) { mutableStateOf(false) }
    if (details) DetailSheet(stringResource(R.string.next_transfer_details), { details = false }) {
        ListItem(headlineContent = { Text(name) }, leadingContent = { AppIcon(R.drawable.outline_description_24) },
            supportingContent = { Text(stringResource(if (record.outgoing) R.string.next_outbound else R.string.next_inbound)
                + " · " + t(record.stateKey())) })
        LiveTransferMeasurements(record, peer, host.chatController)
        if (route.isNotBlank()) Fact(stringResource(R.string.detail_connection),route)
        Fact(stringResource(R.string.detail_time),java.text.DateFormat.getDateTimeInstance().format(java.util.Date(record.info.time)))
        Fact(stringResource(R.string.detail_mime),record.info.mime)
        Disclosure(stringResource(R.string.detail_technical)) {
            androidx.compose.foundation.text.selection.SelectionContainer {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Fact("ID",record.info.id)
                    record.info.hash?.let { Fact("SHA-256",it) }
                }
            }
        }
    }
    var showLocation by remember(peer, record.info.id) { mutableStateOf(false) }
    if (showLocation) SavedLocationDialog(host, peer, record) { showLocation = false }
    MessageActionMenu(expanded, onDismiss) {
        Text(t(record.stateKey()), Modifier.padding(horizontal = 18.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelMedium)
        MessageActionItem(stringResource(R.string.next_transfer_details), R.drawable.outline_info_24) {
            onDismiss()
            details = true
        }
        if (complete && record.info.mime.startsWith("image/")) {
            MessageActionItem(t("gallerySave"), R.drawable.outline_photo_24) {
                onDismiss()
                host.saveToGallery(peer, record)
            }
        }
        if (complete && (!record.outgoing || record.info.mime.startsWith("image/"))) {
            MessageActionItem(t("attachmentShowInFolder"), R.drawable.outline_description_24) {
                onDismiss()
                showLocation = true
            }
        }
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
