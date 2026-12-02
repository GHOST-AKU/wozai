package dev.ghost.nearbyim.next

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.IconButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.ghost.nearbyim.R
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** One measure owner for the timeline, IME and dock. The Scaffold reserves the system bars. */
@Composable
internal fun ComposerInputDock(
    modifier: Modifier,
    open: Boolean,
    keepPicker: Boolean,
    replacingKeyboard: Boolean,
    searching: Boolean,
    height: Dp,
    keyboard: WindowInsets,
    systemBottom: WindowInsets,
    picker: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    val animation = animateDpAsState(if (open) height else 0.dp,
        animationSpec = if (open && replacingKeyboard) snap() else tween(160), label = "Emoji dock")
    Layout(
        modifier = modifier,
        content = {
            Box { content() }
            val accessibility = if (open) Modifier else Modifier.semantics { hideFromAccessibility() }
            if (keepPicker) Box(accessibility.clipToBounds().layout { child, viewport ->
                val pickerHeight = height.roundToPx()
                val panel = child.measure(Constraints.fixed(viewport.maxWidth, pickerHeight))
                layout(panel.width, viewport.maxHeight) { panel.placeRelative(0, 0) }
            }) { picker() }
        },
    ) { children, constraints ->
        val width = constraints.maxWidth
        val available = constraints.maxHeight
        val imeHeight = (keyboard.getBottom(this) - systemBottom.getBottom(this)).coerceIn(0, available)
        val requested = if (keepPicker) animation.value.roundToPx().coerceIn(0, available) else 0
        val slot = if (searching) (imeHeight + requested).coerceAtMost(available) else maxOf(imeHeight, requested)
        val bodyHeight = available - slot
        val pickerVisible = slot - imeHeight

        // During a same-height handoff the list receives the same measurement constraints each frame.
        val body = children.first().measure(Constraints.fixed(width, bodyHeight))
        val panel = children.getOrNull(1)?.measure(Constraints.fixed(width, pickerVisible))
        layout(width, available) {
            body.placeRelative(0, 0)
            if (pickerVisible > 0) panel?.placeRelative(0, bodyHeight)
        }
    }
}

internal class ComposerDockControls(
    val focusRequester: FocusRequester,
    val showEmoji: Boolean,
    val toggle: () -> Unit,
    val composerFocused: () -> Unit,
    val dismiss: () -> Unit,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChatComposerDock(
    modifier: Modifier,
    sessionKey: String? = null,
    onPick: (String) -> Unit,
    onDockOpen: ((Boolean) -> Unit)? = null,
    content: @Composable (ComposerDockControls) -> Unit,
) {
    var emoji by rememberSaveable(sessionKey) { mutableStateOf(false) }
    var pickerCreated by remember(sessionKey) { mutableStateOf(emoji) }
    var waitingForKeyboard by remember(sessionKey) { mutableStateOf(false) }
    var replacingKeyboard by remember(sessionKey) { mutableStateOf(false) }
    val emojiSearch = remember(sessionKey) { mutableStateOf(false) }
    var searchingEmoji by emojiSearch
    val composerFocus = remember { FocusRequester() }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val ime = WindowInsets.ime
    val imeTarget = WindowInsets.imeAnimationTarget
    val systemBottom = WindowInsets.navigationBars.union(WindowInsets.displayCutout)
    val density = LocalDensity.current
    val window = LocalWindowInfo.current.containerSize
    val windowHeight = with(density) { window.height.toDp() }.takeIf { it > 0.dp } ?: 600.dp
    val heightLimit = (windowHeight - 176.dp).coerceAtLeast(96.dp)
    val context = LocalContext.current
    val preferences = remember(context) { context.getSharedPreferences("ui", 0) }
    val heightKey = if (window.width > window.height) "nextImeLandscapeDp" else "nextImePortraitDp"
    var observedHeight by remember(preferences, heightKey) { mutableFloatStateOf(preferences.getFloat(heightKey, 0f)) }
    val emojiHeight = if (observedHeight >= 96) observedHeight.dp.coerceAtMost(heightLimit)
        else (windowHeight * .44f).coerceIn(148.dp, 264.dp).coerceAtMost(heightLimit)
    val dockHeight = if (searchingEmoji) minOf(208.dp, emojiHeight) else emojiHeight
    fun rememberKeyboardHeight(height: Int) {
        val dp = with(density) { height.toDp().value }
        if (dp in 96f..800f && dp != observedHeight) {
            observedHeight = dp
            preferences.edit().putFloat(heightKey, dp).apply()
        }
    }
    fun returnToKeyboard(requestFocus: Boolean) {
        waitingForKeyboard = !searchingEmoji
        searchingEmoji = false
        emoji = false
        if (requestFocus) {
            composerFocus.requestFocus()
            keyboard?.show()
        }
    }
    LaunchedEffect(context) { EmojiPickerCatalog.load(context.applicationContext) }
    LaunchedEffect(ime, imeTarget, systemBottom, density, heightKey, emoji, waitingForKeyboard) {
        if (emoji || waitingForKeyboard) return@LaunchedEffect
        snapshotFlow {
            val shown = ime.getBottom(density)
            if (shown == imeTarget.getBottom(density)) shown - systemBottom.getBottom(density) else 0
        }.collect(::rememberKeyboardHeight)
    }
    LaunchedEffect(waitingForKeyboard, sessionKey) {
        if (!waitingForKeyboard) return@LaunchedEffect
        // A hardware keyboard or a denied show request may leave the IME hidden.
        withTimeoutOrNull(700) {
            snapshotFlow {
                val bottom = ime.getBottom(density)
                val target = imeTarget.getBottom(density)
                val keyboardHeight = bottom - systemBottom.getBottom(density)
                keyboardHeight > 0 && (target in 1..bottom || keyboardHeight >= with(density) { emojiHeight.roundToPx() })
            }.first { it }
        }
        waitingForKeyboard = false
    }
    BackHandler(emoji) {
        if (searchingEmoji) {
            focus.clearFocus()
            keyboard?.hide()
        }
        emoji = false
        searchingEmoji = false
    }

    fun toggle() {
        if (emoji) {
            returnToKeyboard(requestFocus = true)
            return
        }
        val bottom = ime.getBottom(density)
        val bars = systemBottom.getBottom(density)
        replacingKeyboard = bottom > bars
        if (replacingKeyboard) {
            val target = imeTarget.getBottom(density)
            rememberKeyboardHeight((if (target > bars) target else bottom) - bars)
        }
        waitingForKeyboard = false
        pickerCreated = true
        emoji = true
        keyboard?.hide()
        focus.clearFocus()
    }
    val open = emoji || waitingForKeyboard
    if (onDockOpen != null) {
        SideEffect { onDockOpen(open) }
        DisposableEffect(Unit) { onDispose { onDockOpen(false) } }
    }
    ComposerInputDock(modifier, open, pickerCreated, replacingKeyboard, searchingEmoji,
        dockHeight, ime, systemBottom, picker = {
            key(sessionKey) { EmojiPanel(dockHeight, searchState = emojiSearch, active = emoji) {
                if (emoji) onPick(it)
            } }
        }) {
        content(ComposerDockControls(composerFocus, emoji, ::toggle,
            { if (emoji) returnToKeyboard(requestFocus = false) },
            {
                focus.clearFocus()
                keyboard?.hide()
                emoji = false
                searchingEmoji = false
                waitingForKeyboard = false
            }))
    }
}

@Composable
internal fun ComposerEmojiButton(dock: ComposerDockControls, enabled: Boolean = true) {
    IconButton(onClick = dock.toggle, enabled = enabled) {
        AppIcon(if (dock.showEmoji) R.drawable.outline_keyboard_24 else R.drawable.outline_emoji_emotions_24,
            t(if (dock.showEmoji) "emojiKeyboard" else "emoji"))
    }
}
