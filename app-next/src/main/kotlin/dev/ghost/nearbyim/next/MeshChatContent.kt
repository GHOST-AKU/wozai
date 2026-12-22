package dev.ghost.nearbyim.next

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import android.widget.Toast
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ghost.nearbyim.AndroidText
import dev.ghost.nearbyim.R
import dev.ghost.nearbyim.mesh.MeshMessage
import dev.ghost.nearbyim.mesh.MeshSnapshot
import dev.ghost.nearbyim.mesh.MeshText
import java.time.LocalDate

/** Chat presentation contains no radio or service ownership. */
@Composable
internal fun MeshChatContent(
    state: MeshSnapshot, draft: String, sending: Boolean,
    onDraft: (String) -> Unit, onSend: () -> Unit,
    onOptions: () -> Unit, onPrivate: () -> Unit,
    statusIssue: String? = null,
    statusAction: @Composable () -> Unit = {},
    bodyLimit: Int = MeshText.MAX_BODY,
    privateState: NextState? = null,
    onDockOpen: ((Boolean) -> Unit)? = null,
    reply: String? = null,
    onCancelReply: () -> Unit = {},
    messageOptions: (MeshMessage) -> TextMessageOptions = { TextMessageOptions() },
) {
    var editor by remember { mutableStateOf(TextFieldValue(draft, TextRange(draft.length))) }
    if (editor.text != draft) editor = TextFieldValue(draft, TextRange(editor.selection.end.coerceAtMost(draft.length)))
    fun edit(value: TextFieldValue) {
        if (value.text.length <= 4096) {
            editor = value
            if (value.text != draft) onDraft(value.text)
        }
    }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val calendar = rememberChatCalendar()
    val timeline = remember(state.messages) { meshTimeline(state.messages) }
    val messages = timeline.messages.asReversed()
    val days = remember(messages, calendar.zone) { messages.map { calendar.day(it.createdMillis) } }
    ChatComposerDock(Modifier.fillMaxSize(), onPick = { edit(insertEmoji(editor, it)) },
        canBackspace = editor.selection.max > 0, onBackspace = { edit(deletePreviousCharacter(editor)) },
        onDockOpen = onDockOpen) { dock ->
        LaunchedEffect(reply) { if (reply != null) dock.focusRequester.requestFocus() }
        Column(Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(end = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MainPageTitle(
                    stringResource(R.string.mesh_title),
                    Modifier.weight(1f).align(Alignment.Top).testTag("nearby-title"),
                )
                NetworkStatusButton(privateState, state.directDeviceCount, onPrivate)
                IconButton(onClick = onOptions) {
                    AppIcon(R.drawable.outline_more_vert_24, stringResource(R.string.mesh_options))
                }
            }
            val status = statusIssue ?: when {
                state.starting -> stringResource(R.string.mesh_starting)
                !state.running -> stringResource(R.string.mesh_waiting_restore)
                state.neighbors.isEmpty() -> stringResource(R.string.mesh_running)
                else -> null
            }
            if (status != null) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(status, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (statusIssue != null) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant)
                statusAction()
            }
            if (messages.isEmpty()) {
                Text(stringResource(R.string.mesh_empty),
                    Modifier.weight(1f).padding(horizontal = 16.dp, vertical = 12.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                // Keep the latest item anchored for scrollable history, with short lists laid out from the top.
                LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("mesh-timeline"), state = list, reverseLayout = true,
                    verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.Top),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp)) {
                    itemsIndexed(messages, key = { _, message -> message.id }) { index, message ->
                        val day = days[index]
                        val startsDay = day != null && day != days.getOrNull(index + 1)
                        Column {
                            if (day != null && startsDay && (day != calendar.today || index < days.lastIndex)) {
                                ChatDayHeading(message.createdMillis, day, calendar.today)
                            }
                            val stamps = timeline.stamps(message.id)
                            val options = messageOptions(message)
                            val mine = stamps.firstOrNull { it.own }?.emoji
                            val react = options.emojiReply
                            val target = splitQuote(message.body)?.first?.let { meshReplyId(it) }
                            val jump: (() -> Unit)? = target?.let { id ->
                                {
                                    val position = messages.indexOfFirst { it.id == id }
                                    if (position < 0) Toast.makeText(context, R.string.next_missing_original, Toast.LENGTH_SHORT).show()
                                    else scope.launch { list.scrollToItem(position) }
                                    Unit
                                }
                            }
                            MeshMessageBubble(message, day, options.copy(selectedEmoji = mine, jump = jump,
                                emojiReply = react?.let { send -> { pick -> send(if (mine == pick) "↩" else pick) } }), stamps)
                        }
                    }
                }
            }
            MeshComposer(editor, draft, ::edit, dock, bodyLimit, state.running && !sending, onSend, reply, onCancelReply)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MeshMessageBubble(message: MeshMessage, day: LocalDate?, options: TextMessageOptions,
                              stamps: List<ReactionStamp>) {
    val scheme = MaterialTheme.colorScheme
    val context = LocalContext.current
    val time = remember(context, message.createdMillis, day) {
        if (day == null) null else AndroidText.date(context, message.createdMillis, "jm")
    }
    BoxWithConstraints(Modifier.fillMaxWidth(),
        contentAlignment = if (message.own) Alignment.CenterEnd else Alignment.CenterStart) {
        val shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp,
            bottomStart = if (message.own) 16.dp else 4.dp, bottomEnd = if (message.own) 4.dp else 16.dp)
        ReactionBubble(message.own, stamps) {
            Surface(Modifier.widthIn(max = minOf(520.dp, maxWidth * .9f)),
                shape = shape,
                color = if (message.own) accentFill else scheme.surfaceContainerHigh,
                contentColor = if (message.own) accentFill.contrastingInk() else scheme.onSurface) {
                TextMessageActions(message.body, shape, options = options) {
                    Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                        if (!message.own) {
                            Text(message.nickname ?: message.origin.take(12), style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            QuotedMessageText(message.body, jump = options.jump, mesh = true)
                            if (time != null) {
                                Text(time, Modifier.align(Alignment.CenterVertically),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = LocalContentColor.current)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MeshComposer(
    editor: TextFieldValue,
    draft: String,
    onDraft: (TextFieldValue) -> Unit,
    dock: ComposerDockControls,
    bodyLimit: Int,
    ready: Boolean,
    onSend: () -> Unit,
    reply: String?,
    onCancelReply: () -> Unit,
) {
    val bytes = remember(draft, reply) { quotedText(reply, draft).toByteArray(Charsets.UTF_8).size }
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
        reply?.let { quote ->
            Box(Modifier.padding(bottom = 6.dp)) { ReplyPreview(meshReplyLabel(quote), onCancelReply) }
        }
        if (bytes > bodyLimit - 248) Text(
            if (bytes > bodyLimit) stringResource(R.string.mesh_too_long, bodyLimit) else "$bytes / $bodyLimit",
            Modifier.padding(start = 12.dp, bottom = 4.dp),
            style = MaterialTheme.typography.labelSmall,
            color = if (bytes > bodyLimit) scheme.error else scheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
            TextField(value = editor, onValueChange = onDraft,
                placeholder = { Text(stringResource(R.string.mesh_input)) },
                modifier = Modifier.weight(1f).focusRequester(dock.focusRequester)
                    .onFocusChanged { if (it.isFocused) dock.composerFocused() },
                shape = RoundedCornerShape(28.dp), maxLines = 4, isError = bytes > bodyLimit,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = scheme.surfaceContainerHigh,
                    unfocusedContainerColor = scheme.surfaceContainer,
                    errorContainerColor = scheme.surfaceContainer,
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                    errorIndicatorColor = Color.Transparent,
                ),
                leadingIcon = { ComposerEmojiButton(dock) })
            FilledIconButton(colors = sendButtonColors(), onClick = onSend, modifier = Modifier.padding(bottom = 4.dp),
                enabled = ready && draft.isNotBlank() && bytes <= bodyLimit) {
                AppIcon(R.drawable.outline_send_24, stringResource(R.string.mesh_send))
            }
        }
    }
}
