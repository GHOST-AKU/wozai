package dev.ghost.nearbyim.next

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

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
