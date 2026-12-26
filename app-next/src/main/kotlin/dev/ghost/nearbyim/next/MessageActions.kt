package dev.ghost.nearbyim.next

import androidx.compose.foundation.lazy.items
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ClipDescription
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import dev.ghost.nearbyim.R

@Composable
internal fun Modifier.messageLongPress(label: String, onOpen: () -> Unit): Modifier {
    val haptic = LocalHapticFeedback.current
    val openMenu by rememberUpdatedState(onOpen)
    return pointerInput(haptic) {
        detectTapGestures(onLongPress = {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            openMenu()
        })
    }.semantics(mergeDescendants = true) {
        onLongClick(label) { openMenu(); true }
    }
}

internal fun copySensitiveText(context: Context, label: String, text: String) {
    val clip = ClipData.newPlainText(label, text)
    if (Build.VERSION.SDK_INT >= 33) clip.description.extras = PersistableBundle().apply {
        putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
    }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}

@Composable
internal fun TextMessageActions(body: String, shape: Shape, modifier: Modifier = Modifier,
                                options: TextMessageOptions = TextMessageOptions(),
                                content: @Composable () -> Unit) {
    val context = LocalContext.current
    val label = stringResource(R.string.next_message_actions)
    var menu by remember { mutableStateOf(false) }
    var select by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val accent = MaterialTheme.colorScheme.primary
    val outline = if (menu) Modifier.border(1.dp, accent.copy(alpha = .65f), shape) else Modifier
    Box(modifier.then(outline).messageLongPress(label) { menu = true }) {
        content()
        MessageActionMenu(menu, onDismiss = { menu = false }) {
            options.emojiReply?.let { respond ->
                Row(Modifier.widthIn(max = 310.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    for (emoji in quickEmoji) {
                        IconToggleButton(checked = options.selectedEmoji == emoji, onCheckedChange = {
                            menu = false
                            respond(emoji)
                        }, colors = IconButtonDefaults.iconToggleButtonColors(
                            checkedContainerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                            Text(emoji, style = MaterialTheme.typography.titleLarge)
                        }
                    }
                }
                HorizontalDivider(Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
            }
            options.reply?.let { reply -> MessageActionItem(stringResource(R.string.next_notification_reply), R.drawable.outline_reply_24) {
                menu = false
                reply()
            } }
            options.edit?.let { edit -> MessageActionItem(stringResource(R.string.next_edit), R.drawable.outline_description_24) {
                menu = false
                edit()
            } }
            options.recall?.let { recall -> MessageActionItem(stringResource(R.string.next_recall), R.drawable.outline_delete_24) {
                menu = false
                recall()
            } }
            options.forward?.let { forward -> MessageActionItem(stringResource(R.string.next_forward_message), R.drawable.outline_forward_24) {
                menu = false
                forward()
            } }
            MessageActionItem(stringResource(R.string.next_copy_message), R.drawable.outline_content_copy_24) {
                menu = false
                copySensitiveText(context, label, body)
            }
            MessageActionItem(stringResource(R.string.next_select_message_text), R.drawable.outline_select_text_24) {
                menu = false
                select = true
            }
            if (options.delete != null) MessageActionItem(stringResource(R.string.next_delete_message), R.drawable.outline_delete_24) {
                menu = false
                confirmDelete = true
            }
        }
    }
    if (select) AlertDialog(onDismissRequest = { select = false }, title = { Text(stringResource(R.string.next_select_message_text)) },
        text = { SelectionContainer(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) { Text(body) } },
        confirmButton = { TextButton(onClick = { select = false }) { Text(t("close")) } })
    if (confirmDelete) AlertDialog(onDismissRequest = { confirmDelete = false },
        title = { Text(stringResource(R.string.next_delete_message)) },
        text = { Text(stringResource(R.string.next_delete_message_local)) },
        confirmButton = { TextButton(onClick = { confirmDelete = false; options.delete?.invoke() }) {
            Text(stringResource(R.string.next_delete_message))
        } }, dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(t("cancel")) } })
}

internal data class TextMessageOptions(
    val edit: (() -> Unit)? = null,
    val recall: (() -> Unit)? = null,
    val reply: (() -> Unit)? = null,
    val forward: (() -> Unit)? = null,
    val delete: (() -> Unit)? = null,
    val jump: (() -> Unit)? = null,
    val selectedEmoji: String? = null,
    val emojiReply: ((String) -> Unit)? = null,
)

// Quoted replies remain readable as ordinary text on older clients.
internal fun splitQuote(text: String): Pair<String, String>? {
    val separator = text.indexOf("\n\n")
    if (!text.startsWith("> ") || separator !in 3..242 || text.indexOf('\n') != separator ||
        text.length <= separator + 2) return null
    return text.substring(2, separator) to text.substring(separator + 2)
}

internal fun quotePreview(text: String): String {
    val source = splitQuote(text)?.second ?: text
    val line = source.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
    val length = line.codePointCount(0, line.length)
    return if (length <= 64) line else line.substring(0, line.offsetByCodePoints(0, 64)) + "…"
}

internal fun quotedText(quote: String?, text: String): String =
    if (quote.isNullOrBlank()) text else "> $quote\n\n$text"

private val meshReplySuffix = Regex(""" 〔↩1m:([0-9a-f]{64})〕$""")
internal fun meshReplyId(header: String) = meshReplySuffix.find(header)?.groupValues?.get(1)
internal fun meshReplyLabel(header: String) = meshReplySuffix.replace(header, "")

@Composable
internal fun QuotedMessageText(body: String, modifier: Modifier = Modifier,
                               jump: (() -> Unit)? = null, mesh: Boolean = false, onFold: (Boolean) -> Unit = {}) {
    val quoted = remember(body) { splitQuote(body) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        if (quoted != null) Surface(modifier = if (jump != null) Modifier.clickable(onClick = jump) else Modifier,
            shape = RoundedCornerShape(6.dp),
            color = LocalContentColor.current.copy(alpha = .08f)) {
            Text(if (mesh) meshReplyLabel(quoted.first) else quoted.first, Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        var expanded by rememberSaveable(body) { mutableStateOf(false) }
        var overflow by remember(body) { mutableStateOf(false) }
        val folded = overflow && !expanded
        LaunchedEffect(folded) { onFold(folded) }
        val text = quoted?.second ?: body
        val style = MaterialTheme.typography.bodyLarge
        if (expanded) {
            // Keep the surface, press target and popup anchor within the viewport.
            // Split only at line boundaries so wrapping and grapheme clusters survive.
            val blocks = remember(text) {
                text.lineSequence().chunked(24).map { it.joinToString("\n") }.toList()
            }
            val limit = minOf(400.dp, LocalConfiguration.current.screenHeightDp.dp * .46f)
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = limit)) {
                items(blocks.size) { index -> Text(blocks[index], style = style) }
            }
        } else {
            Text(text, style = style, maxLines = 10, overflow = TextOverflow.Ellipsis,
                onTextLayout = { overflow = it.hasVisualOverflow })
        }
        if (overflow || expanded) {
            TextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.textButtonColors(contentColor = LocalContentColor.current)) {
                Text(stringResource(if (expanded) R.string.next_collapse else R.string.next_expand))
            }
        }
    }
}

@Composable
internal fun ReplyPreview(quote: String, onCancel: () -> Unit) {
    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AppIcon(R.drawable.outline_reply_24)
            Text(quote, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            IconButton(onClick = onCancel) { AppIcon(R.drawable.outline_close_24, t("cancel")) }
        }
    }
}

@Composable
internal fun ForwardTextDialog(conversations: List<dev.ghost.nearbyim.ChatStore.Conversation>,
                               onDismiss: () -> Unit, title: String = stringResource(R.string.next_forward_message),
                               preview: String? = null,
                               onSelect: (dev.ghost.nearbyim.ChatStore.Conversation) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var selected by remember { mutableStateOf<String?>(null) }
    val target = conversations.firstOrNull { it.id == selected }
    DetailSheet(title, onDismiss) {
        if (preview != null) Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(16.dp)) {
            Text(preview, Modifier.fillMaxWidth().padding(14.dp), maxLines = 4, overflow = TextOverflow.Ellipsis)
        }
        if (target != null) {
            Fact(stringResource(R.string.detail_target),target.name.ifBlank { t("unnamedDevice") })
            Row {
                TextButton(onClick = { selected=null }) { Text(t("cancel")) }
                Button(onClick = { onSelect(target) }) { Text(stringResource(R.string.detail_forward_confirm)) }
            }
        } else {
            OutlinedTextField(query,{query=it},singleLine=true,modifier=Modifier.fillMaxWidth(),
                label={Text(t("searchChats"))},leadingIcon={AppIcon(R.drawable.outline_search_24)})
            val matches = conversations.filter { it.name.contains(query,true) }
            if (matches.isEmpty()) Text(t(if (query.isBlank()) "emptyChat" else "noSearchResultsTitle"))
            LazyColumn(Modifier.fillMaxWidth().heightIn(max=320.dp)) {
                items(matches,key={it.id}) { chat ->
                    ListItem(modifier=Modifier.clickable {
                        if (preview == null) onSelect(chat) else selected=chat.id
                    },headlineContent={Text(chat.name.ifBlank { t("unnamedDevice") })},
                        leadingContent={ InitialAvatar(chat.name) })
                }
            }
        }
    }
}

@Composable
internal fun MessageActionMenu(expanded: Boolean, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val scheme = MaterialTheme.colorScheme
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        modifier = Modifier.widthIn(min = 184.dp),
        offset = DpOffset(0.dp, 4.dp),
        shape = RoundedCornerShape(20.dp),
        containerColor = scheme.surfaceContainerHigh,
        tonalElevation = 0.dp,
        shadowElevation = 6.dp,
        border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = .55f)),
        content = content,
    )
}

@Composable
internal fun MessageActionItem(label: String, @DrawableRes icon: Int, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(label) }, onClick = onClick,
        modifier = Modifier.padding(horizontal = 6.dp).clip(RoundedCornerShape(12.dp)),
        leadingIcon = { AppIcon(icon) }, contentPadding = PaddingValues(horizontal = 12.dp))
}
