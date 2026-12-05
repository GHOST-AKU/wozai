package dev.ghost.nearbyim.next

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ClipDescription
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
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
                                content: @Composable () -> Unit) {
    val context = LocalContext.current
    val label = stringResource(R.string.next_message_actions)
    var menu by remember { mutableStateOf(false) }
    var select by remember { mutableStateOf(false) }
    val accent = MaterialTheme.colorScheme.primary
    val outline = if (menu) Modifier.border(1.dp, accent.copy(alpha = .65f), shape) else Modifier
    Box(modifier.then(outline).messageLongPress(label) { menu = true }) {
        content()
        MessageActionMenu(menu, onDismiss = { menu = false }) {
            MessageActionItem(stringResource(R.string.next_copy_message), R.drawable.outline_content_copy_24) {
                menu = false
                copySensitiveText(context, label, body)
            }
            MessageActionItem(stringResource(R.string.next_select_message_text), R.drawable.outline_select_text_24) {
                menu = false
                select = true
            }
        }
    }
    if (select) AlertDialog(onDismissRequest = { select = false }, title = { Text(stringResource(R.string.next_select_message_text)) },
        text = { SelectionContainer(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) { Text(body) } },
        confirmButton = { TextButton(onClick = { select = false }) { Text(t("close")) } })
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
