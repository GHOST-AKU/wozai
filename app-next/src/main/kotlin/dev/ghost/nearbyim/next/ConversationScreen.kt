@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.ghost.nearbyim.next

import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ghost.nearbyim.AndroidText
import dev.ghost.nearbyim.ChatStore
import dev.ghost.nearbyim.MainActivity
import dev.ghost.nearbyim.R

private enum class ConversationActivity { TODAY, RECENT, EARLIER, EMPTY }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ConversationScreen(
    state: NextState,
    host: MainActivity,
    currentPane: String?,
    onSelect: (ChatStore.Conversation) -> Unit,
    meshDeviceCount: Int?,
    onOpenPrivateDevices: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }

    val vivid = LocalVivid.current
    val focus = LocalFocusManager.current
    val calendar = rememberChatCalendar()
    val conversations = remember(state.conversations, query, calendar) {
        state.conversations.filter { it.name.contains(query, true) || it.preview.contains(query, true) }
            .sortedByDescending { it.time }
            .groupBy { conversation ->
                val day = calendar.day(conversation.time)
                when {
                    day == null -> ConversationActivity.EMPTY
                    day >= calendar.today -> ConversationActivity.TODAY
                    day >= calendar.today.minusDays(6) -> ConversationActivity.RECENT
                    else -> ConversationActivity.EARLIER
                }
            }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            MainPageTitle(t("app"), Modifier.weight(1f).align(Alignment.Top), brand = true)
            NetworkStatusButton(state, meshDeviceCount, onOpenPrivateDevices)
        }
        if (vivid) ConversationSearch(query, { query = it }) { focus.clearFocus() }
        else DockedSearchBar(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            inputField = {
                SearchBarDefaults.InputField(
                    query = query, onQueryChange = { query = it }, onSearch = { focus.clearFocus() },
                    expanded = false, onExpandedChange = {},
                    placeholder = { Text(stringResource(R.string.next_search_all)) },
                    leadingIcon = { AppIcon(R.drawable.outline_search_24) },
                    trailingIcon = {
                        if (query.isNotEmpty()) IconButton(onClick = { query = "" }) {
                            AppIcon(R.drawable.outline_close_24, t("clearSearch"))
                        }
                    },
                )
            },
            expanded = false, onExpandedChange = {},
            colors = SearchBarDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        ) {}
        Spacer(Modifier.height(8.dp))
        if (!state.ready) LinearWavyProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (query.isNotBlank()) {
                HistoryResults(host, query.trim(), null, state) { chat, key ->
                    focus.clearFocus()
                    host.searchTarget = key?.let { chat.id to it }
                    onSelect(chat)
                }
            } else if (conversations.isEmpty()) {
                EmptyState(R.drawable.outline_chat_bubble_24,
                    t(if (query.isEmpty()) "noChatsTitle" else "noSearchResultsTitle"),
                    t(if (query.isEmpty()) "noChatsBody" else "noSearchResultsBody"),
                    Modifier.align(Alignment.Center))
            } else {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
                    val firstGroup = ConversationActivity.entries.firstOrNull { it in conversations }
                    for (group in ConversationActivity.entries) {
                        val rows = conversations[group] ?: continue
                        if (!vivid) item(key = group) {
                            Text(when (group) {
                                ConversationActivity.TODAY -> t("today")
                                ConversationActivity.RECENT -> stringResource(R.string.next_recent_chats)
                                ConversationActivity.EARLIER -> t("earlier")
                                ConversationActivity.EMPTY -> t("noMessageTitle")
                            }, Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp).semantics { heading() },
                                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        items(rows, key = { it.id }) { conversation ->
                            if (vivid && (group != firstGroup || conversation.id != rows.first().id)) {
                                HorizontalDivider(Modifier.padding(start = 80.dp), thickness = .5.dp,
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .7f))
                            }
                            ConversationRow(conversation, host, currentPane, calendar,
                                connected = conversation.id in state.connectedPeers,
                                onClick = { onSelect(conversation) })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConversationRow(
    conversation: ChatStore.Conversation,
    host: MainActivity,
    currentPane: String?,
    calendar: ChatCalendar,
    connected: Boolean,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val vivid = LocalVivid.current
    val selected = currentPane == conversation.id
    val interaction = if (currentPane == null) Modifier.clickable(onClick = onClick)
        else Modifier.selectable(selected = selected, onClick = onClick)
    val preview = when {
        conversation.preview.isBlank() -> t("noMessageTitle")
        conversation.outgoing && conversation.state.isNotEmpty() ->
            t("chatPreviewState", AndroidText.messageState(context, conversation.state), conversation.preview)
        else -> conversation.preview
    }
    ListItem(
        modifier = interaction.testTag("conversation-${conversation.id}"),
        colors = ListItemDefaults.colors(containerColor = if (selected) MaterialTheme.colorScheme.surfaceContainer
            else MaterialTheme.colorScheme.surface),
        leadingContent = { DeviceAvatar(host.avatarRoot(conversation.id), conversation.name) },
        headlineContent = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(conversation.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontWeight = if (vivid) FontWeight.SemiBold else FontWeight.Medium)
                if (conversation.time > 0) {
                    val day = calendar.day(conversation.time)
                    val format = when {
                        day == calendar.today -> "jm"
                        day?.year == calendar.today.year -> "MMMd"
                        else -> "yMMMd"
                    }
                    val date = remember(context, conversation.time, day, format) {
                        AndroidText.date(context, conversation.time, format)
                    }
                    Text(date, maxLines = 1,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                }
            }
        },
        supportingContent = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(preview, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (vivid) MaterialTheme.colorScheme.onSurfaceVariant else LocalContentColor.current)
                if (connected) Text(t("connectedIndicator"), maxLines = 1, color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelSmall)
            }
        },
    )
}

@Composable
internal fun HistoryResults(
    host: MainActivity, query: String, peer: String?, state: NextState,
    open: (ChatStore.Conversation, String?) -> Unit
) {
    var page by remember(query, peer) { mutableIntStateOf(0) }
    var hits by remember(query, peer, page) { mutableStateOf<List<ChatStore.Hit>?>(null) }
    val source = host.chatController
    LaunchedEffect(query, peer, page, source, state.messages, state.conversations.firstOrNull()?.time) {
        if (source == null) return@LaunchedEffect
        kotlinx.coroutines.delay(200)
        try {
            val rows = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                source.search(query, peer, page * 50).get()
            }
            if (page > 0 && rows.isEmpty()) page-- else hits = rows
        } catch (error: java.util.concurrent.ExecutionException) {
            host.showNotice(host.text("androidStorageFailure"))
            hits = emptyList()
        }
    }
    val direct = if (peer != null || page > 0) emptyList() else state.conversations.filter { it.name.contains(query,true) }
    val results = hits
    if (results == null) LinearWavyProgressIndicator(Modifier.fillMaxWidth())
    else if (results.isEmpty() && direct.isEmpty()) {
        Text(t("noSearchResultsTitle"), Modifier.padding(24.dp))
    } else key(query, peer, page) {
        LazyColumn(Modifier.fillMaxSize()) {
            items(direct) { chat ->
                ListItem(headlineContent = { Text(chat.name) },
                    leadingContent = { AppIcon(R.drawable.outline_chat_bubble_24) },
                    modifier = Modifier.clickable { open(chat,null) })
            }
            items(results.take(50)) { hit ->
                val chat = hit.conversation()
                ListItem(
                    headlineContent = { Text(chat.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text(hit.excerpt(), maxLines = 3, overflow = TextOverflow.Ellipsis) },
                    overlineContent = { Text(java.text.DateFormat.getDateTimeInstance().format(java.util.Date(chat.time))) },
                    leadingContent = { AppIcon(R.drawable.outline_search_24) },
                    modifier = Modifier.clickable { open(chat, hit.key()) })
            }
            if (page > 0 || results.size > 50) item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                    TextButton(enabled = page > 0, onClick = { page-- }) { Text("←") }
                    Text((page+1).toString())
                    TextButton(enabled = results.size > 50, onClick = { page++ }) { Text("→") }
                }
            }
        }
    }
}

@Composable
private fun ConversationSearch(query: String, change: (String) -> Unit, done: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp), color = colors.surfaceContainer,
        shape = RoundedCornerShape(15.dp)) {
        BasicTextField(value = query, onValueChange = change, singleLine = true,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { done() }),
            cursorBrush = SolidColor(colors.primary),
            decorationBox = { input ->
                CompositionLocalProvider(LocalContentColor provides colors.onSurfaceVariant) {
                    Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AppIcon(R.drawable.outline_search_24, modifier = Modifier.size(21.dp))
                        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                            if (query.isEmpty()) Text(stringResource(R.string.next_search_all),
                                style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            input()
                        }
                        if (query.isNotEmpty()) IconButton(onClick = { change("") }) {
                            AppIcon(R.drawable.outline_close_24, t("clearSearch"), Modifier.size(19.dp))
                        }
                    }
                }
            })
    }
}
