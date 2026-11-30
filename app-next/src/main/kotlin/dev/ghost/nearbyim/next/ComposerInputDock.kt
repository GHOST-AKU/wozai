package dev.ghost.nearbyim.next

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The Scaffold already reserves the IME inset. The dock only supplies the height still missing. */
@Composable
internal fun ComposerInputDock(
    open: Boolean,
    replacingKeyboard: Boolean,
    searching: Boolean,
    height: Dp,
    consumedInsets: WindowInsets,
    keyboard: WindowInsets,
    systemBottom: WindowInsets,
    content: @Composable () -> Unit,
) {
    val animation = animateDpAsState(if (open) height else 0.dp,
        animationSpec = if (open && replacingKeyboard) snap() else tween(160), label = "Emoji dock")
    val visible by remember(animation) { derivedStateOf { animation.value > 0.dp } }
    if (!open && !visible) return
    Layout(content = content, modifier = Modifier.fillMaxWidth().clipToBounds()) { measurables, constraints ->
        val coveredByKeyboard = if (searching) 0 else
            (minOf(keyboard.getBottom(this), consumedInsets.getBottom(this)) - systemBottom.getBottom(this)).coerceAtLeast(0)
        val panelHeight = height.roundToPx().coerceAtMost(constraints.maxHeight)
        val remaining = (animation.value.roundToPx() - coveredByKeyboard).coerceIn(0, panelHeight)
        // Keep the emoji grid measured at its resting size while the IME clips the shared slot.
        val panel = measurables.single().measure(constraints.copy(minHeight = panelHeight, maxHeight = panelHeight))
        layout(panel.width, remaining) { if (remaining > 0) panel.placeRelative(0, 0) }
    }
}
