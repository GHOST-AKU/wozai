@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.ghost.nearbyim.next

import android.content.Context
import android.icu.text.BreakIterator
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.ghost.nearbyim.AppLanguage
import dev.ghost.nearbyim.R
import dev.ghost.nearbyim.core.EmojiCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

/** Replace the selected range without moving the cursor to the end of the draft. */
internal fun insertEmoji(value: TextFieldValue, text: String): TextFieldValue {
    val start = value.selection.min.coerceIn(0, value.text.length)
    val end = value.selection.max.coerceIn(start, value.text.length)
    return TextFieldValue(value.text.replaceRange(start, end, text), TextRange(start + text.length))
}

internal fun deletePreviousCharacter(value: TextFieldValue): TextFieldValue {
    val cursor = value.selection.start
    if (!value.selection.collapsed) return insertEmoji(value, "")
    if (cursor == 0) return value

    val boundaries = BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(value.text) }
    val end = if (boundaries.isBoundary(cursor)) cursor else boundaries.following(cursor)
    return insertEmoji(value.copy(selection = TextRange(boundaries.preceding(end), end)), "")
}

private val categoryIcons = listOf(
    R.drawable.outline_history_24, R.drawable.outline_emoji_emotions_24, R.drawable.outline_front_hand_24,
    R.drawable.outline_pets_24, R.drawable.outline_restaurant_24, R.drawable.outline_directions_car_24,
    R.drawable.outline_sports_soccer_24, R.drawable.outline_lightbulb_24, R.drawable.outline_tag_24,
    R.drawable.outline_flag_24,
)

private data class EmojiBubbleSelection(
    val anchor: Rect,
    val entry: EmojiCatalog.Entry,
    val variants: List<EmojiCatalog.Entry>,
)

internal class EmojiPickerCatalog private constructor(val data: EmojiCatalog) {
    val categories = EmojiCatalog.CATEGORIES.map { data.browse(it, "", Locale.ROOT, "") }

    companion object {
        @Volatile private var cached: EmojiPickerCatalog? = null
        private val loader = Mutex()

        suspend fun load(context: Context): EmojiPickerCatalog? = cached ?: withContext(Dispatchers.Default) {
            loader.withLock {
                cached ?: runCatching {
                    context.resources.openRawResource(R.raw.emoji_catalog).use { EmojiPickerCatalog(EmojiCatalog(it)) }
                }.getOrNull()?.also { cached = it }
            }
        }
    }
}

private class EmojiAnchor {
    var coordinates: LayoutCoordinates? = null
}

@Composable
internal fun EmojiPanel(
    height: Dp,
    searchState: MutableState<Boolean> = remember { mutableStateOf(false) },
    active: Boolean = true,
    dragHandle: @Composable () -> Unit = {},
    onBackspace: (() -> Unit)? = null,
    onPick: (String) -> Unit,
) {
    val context = LocalContext.current
    val preferences = remember { context.getSharedPreferences("ui", 0) }
    var catalog by remember { mutableStateOf<EmojiPickerCatalog?>(null) }
    var failed by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var searching by searchState
    var category by remember { mutableIntStateOf(0) }
    var recent by remember { mutableStateOf(preferences.getString("emojiRecent", "") ?: "") }
    var bubble by remember { mutableStateOf<EmojiBubbleSelection?>(null) }
    val origin = remember { EmojiAnchor() }
    BackHandler(active && bubble != null) { bubble = null }
    val searchFocus = remember { FocusRequester() }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val locale = AppLanguage.locale(context)
    LaunchedEffect(active) {
        if (!active) {
            bubble = null
            query = ""
        }
    }
    LaunchedEffect(context) {
        catalog = EmojiPickerCatalog.load(context.applicationContext)
        failed = catalog == null
    }
    fun pick(entry: EmojiCatalog.Entry) {
        val data = catalog?.data ?: return
        recent = data.remember(recent, entry)
        preferences.edit().putString("emojiRecent", recent).apply()
        onPick(entry.text)
    }
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth().height(height).testTag("emoji-dock")
            .onGloballyPositioned { origin.coordinates = it }) {
            Column(Modifier.fillMaxSize()) {
                dragHandle()
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(enabled = active, onClick = {
                        if (searching) {
                            focus.clearFocus()
                            keyboard?.hide()
                        }
                        searching = !searching
                        query = ""
                        bubble = null
                    }) {
                        AppIcon(if (searching) R.drawable.outline_close_24 else R.drawable.outline_search_24,
                            t(if (searching) "close" else "emojiSearch"))
                    }
                    if (searching) {
                        OutlinedTextField(query, { query = it }, singleLine = true,
                            placeholder = { Text(t("emojiSearch")) },
                            modifier = Modifier.weight(1f).focusRequester(searchFocus).testTag("emoji-search"))
                        LaunchedEffect(Unit) {
                            searchFocus.requestFocus()
                            keyboard?.show()
                        }
                    } else Text(t("emoji"), Modifier.weight(1f), textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.titleSmall)
                    IconButton(onClick = { onBackspace?.invoke() }, enabled = onBackspace != null) {
                        AppIcon(R.drawable.outline_backspace_24, stringResource(R.string.next_emoji_backspace))
                    }
                }
                val data = catalog
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    when {
                        failed -> Text(t("emojiLoadFailed"), Modifier.padding(horizontal = 16.dp))
                        data == null -> LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                        else -> {
                            val activeQuery = query.takeIf { searching }.orEmpty()
                            val results by produceState<Pair<String, List<EmojiCatalog.Entry>>?>(null, data, activeQuery, locale) {
                                if (activeQuery.isBlank()) value = null
                                else value = activeQuery to withContext(Dispatchers.Default) {
                                    data.data.browse("recent", activeQuery, locale, "")
                                }
                            }
                            val entries = if (activeQuery.isNotBlank()) results?.takeIf { it.first == activeQuery }?.second
                            else remember(data, category, recent) {
                                if (category == 0)
                                    (data.data.browse("recent", "", Locale.ROOT, recent) + data.categories.first()).distinctBy { it.text }
                                else data.categories[category - 1]
                            }
                            if (entries?.isEmpty() == true) Text(t("emojiNoResults"), Modifier.padding(horizontal = 16.dp))
                            if (entries != null) key(category) {
                                LazyVerticalGrid(GridCells.Adaptive(48.dp), Modifier.fillMaxSize(),
                                    contentPadding = PaddingValues(horizontal = 4.dp)) {
                                    items(entries, key = { it.text }) { entry ->
                                        EmojiCell(entry, locale, onPick = { pick(entry) }) { rect ->
                                            val position = origin.coordinates?.takeIf { it.isAttached }?.positionInRoot()
                                            if (position != null)
                                                bubble = EmojiBubbleSelection(rect.translate(-position), entry, data.data.variants(entry))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (!searching) LazyRow(Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 4.dp)) {
                    items(categoryIcons.size) { index ->
                        IconToggleButton(checked = index == category, onCheckedChange = { category = index },
                            modifier = Modifier.size(48.dp),
                            colors = IconButtonDefaults.iconToggleButtonColors(checkedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                checkedContentColor = MaterialTheme.colorScheme.onPrimaryContainer)) {
                            AppIcon(categoryIcons[index], t(if (index == 0) "emojiRecent" else "emojiCategory${index - 1}"))
                        }
                    }
                }
            }
            bubble?.let { selection ->
                Box(Modifier.matchParentSize().pointerInput(Unit) {
                    detectTapGestures(onTap = { bubble = null })
                })
                EmojiNameBubble(selection, locale, maxWidth, Modifier.matchParentSize()) { variant ->
                    bubble = null
                    pick(variant)
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EmojiCell(entry: EmojiCatalog.Entry, locale: Locale, onPick: () -> Unit, onLongPress: (Rect) -> Unit) {
    val anchor = remember { EmojiAnchor() }
    val label = remember(entry, locale) { entry.label(locale) }
    Box(
        Modifier.height(48.dp).fillMaxWidth().onGloballyPositioned { anchor.coordinates = it }
            .combinedClickable(role = Role.Button, onClick = onPick, onLongClick = {
                anchor.coordinates?.takeIf { it.isAttached }?.boundsInRoot()?.let(onLongPress)
            })
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Text(entry.text, style = MaterialTheme.typography.headlineSmall)
    }
}

@Composable
private fun EmojiNameBubble(
    selection: EmojiBubbleSelection,
    locale: Locale,
    availableWidth: Dp,
    modifier: Modifier,
    onPick: (EmojiCatalog.Entry) -> Unit,
) {
    val margin = 8.dp
    val widthLimit = (availableWidth - margin * 2).coerceAtLeast(0.dp)
    val cellWidth = 60.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.5f)
    val columns = minOf(6, selection.variants.size,
        ((widthLimit - margin * 2) / cellWidth).toInt().coerceAtLeast(1))
    val hasChoices = selection.variants.size > 1
    val width = if (hasChoices) (cellWidth * columns + margin * 2).coerceAtMost(widthLimit)
        else minOf(224.dp, widthLimit)
    val title = selection.entry.label(locale)
    val base = selection.variants.firstOrNull { it.text == selection.entry.base }?.label(locale) ?: title

    val bubbleWidth = if (hasChoices) Modifier.width(width) else Modifier.widthIn(max = width)
    Layout(content = {
        Surface(
            modifier = bubbleWidth.testTag("emoji-variants").semantics { paneTitle = title },
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shadowElevation = 6.dp,
        ) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = margin, vertical = 6.dp)) {
                Text(title, Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.titleSmall)
                if (hasChoices) selection.variants.chunked(columns).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                        row.forEach { entry ->
                            val name = entry.label(locale)
                            val caption = name.removePrefix(base).trimStart(':', '：', ' ')
                            TextButton(
                                modifier = Modifier.width(cellWidth).heightIn(min = 56.dp)
                                    .semantics { contentDescription = name },
                                onClick = { onPick(entry) },
                                contentPadding = PaddingValues(horizontal = 2.dp, vertical = 4.dp),
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(entry.text, style = MaterialTheme.typography.headlineSmall)
                                    Text(caption.ifEmpty { stringResource(R.string.next_emoji_default) },
                                        textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
            }
        }
    }, modifier = modifier) { children, constraints ->
        val edge = margin.roundToPx()
        val placeable = children.single().measure(constraints.copy(minWidth = 0, minHeight = 0,
            maxWidth = (constraints.maxWidth - 2 * edge).coerceAtLeast(0),
            maxHeight = (constraints.maxHeight - 2 * edge).coerceAtLeast(0)))
        val maxX = (constraints.maxWidth - placeable.width - edge).coerceAtLeast(edge)
        val maxY = (constraints.maxHeight - placeable.height - edge).coerceAtLeast(edge)
        val x = (selection.anchor.center.x - placeable.width / 2f).roundToInt().coerceIn(edge, maxX)
        val above = selection.anchor.top.roundToInt() - placeable.height - edge
        val below = selection.anchor.bottom.roundToInt() + edge
        val y = (if (above >= edge) above else if (below <= maxY) below else above).coerceIn(edge, maxY)
        layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(x, y) }
    }
}
