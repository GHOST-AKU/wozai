package dev.ghost.nearbyim.next

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ghost.nearbyim.ChatStore
import dev.ghost.nearbyim.mesh.MeshMessage

internal val quickEmoji = listOf("❤️", "👍", "😂", "😮", "😢", "🙏")

// Mesh peers relay the signed text verbatim. Keep this public extension separate
// from NIM4 private events and use the full native Mesh ID.
private val meshReference = Regex(""" 〔↪1m:([A-Za-z0-9_-]{1,96})〕$""")

internal fun meshReactionText(id: String, body: String, emoji: String): String =
    quotedText(quotePreview(body) + " 〔↪1m:$id〕", emoji)

private fun parseMeshReaction(body: String): Pair<String, String>? {
    if (!body.startsWith("> ") || body.length > 260) return null
    val (header, emoji) = splitQuote(body) ?: return null
    if (emoji !in quickEmoji && emoji != "↩") return null
    val match = meshReference.find(header) ?: return null
    return match.groupValues[1] to emoji
}

internal data class ReactionStamp(val id: String, val emoji: String, val own: Boolean)

internal class ReactionTimeline<T> {
    val messages = mutableListOf<T>()
    private val byTarget = mutableMapOf<String, MutableMap<String, ReactionStamp>>()

    fun add(target: String, sender: String, stamp: ReactionStamp) {
        if (stamp.emoji == "↩") byTarget[target]?.remove(sender)
        else byTarget.getOrPut(target) { linkedMapOf() }[sender] = stamp
    }

    fun stamps(key: String): List<ReactionStamp> = byTarget[key]?.values?.toList().orEmpty()
}

internal fun privateTimeline(history: List<ChatStore.Message>): ReactionTimeline<ChatStore.Message> {
    val result = ReactionTimeline<ChatStore.Message>()
    for (message in history) {
        result.messages.add(message)
        if (!message.myReaction.isNullOrEmpty())
            result.add(message.timelineKey, "local", ReactionStamp(message.id, message.myReaction, true))
        if (!message.theirReaction.isNullOrEmpty())
            result.add(message.timelineKey, "remote", ReactionStamp(message.id, message.theirReaction, false))
    }
    return result
}

internal fun meshTimeline(history: List<MeshMessage>): ReactionTimeline<MeshMessage> {
    val result = ReactionTimeline<MeshMessage>()
    for (message in history) {
        val reaction = parseMeshReaction(message.body)
        if (reaction != null) {
            result.add(reaction.first, message.origin, ReactionStamp(message.id, reaction.second, message.own))
        } else result.messages.add(message)
    }
    return result
}

@Composable
internal fun ReactionBubble(
    own: Boolean,
    stamps: List<ReactionStamp>,
    content: @Composable () -> Unit,
) {
    var pressed by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (pressed) .955f else 1f,
        spring(dampingRatio = if (pressed) .9f else .5f, stiffness = 650f), label = "Bubble press")
    Column(horizontalAlignment = if (own) Alignment.Start else Alignment.End,
        verticalArrangement = Arrangement.spacedBy((-7).dp)) {
        Box(Modifier.graphicsLayer { scaleX = scale; scaleY = scale }.pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                pressed = true
                try { waitForUpOrCancellation() } finally { pressed = false }
            }
        }) { content() }
        // Start settled when restoring history. Only new reactions on a visible bubble bounce.
        val pop = remember { Animatable(1f) }
        var displayed by remember { mutableStateOf(stamps) }
        LaunchedEffect(stamps) {
            if (displayed == stamps && pop.value == 1f) return@LaunchedEffect
            if (stamps.isEmpty()) {
                pop.animateTo(0f, tween(140))
                displayed = emptyList()
            } else {
                displayed = stamps
                pop.snapTo(.25f)
                pop.animateTo(1f, spring(dampingRatio = .44f, stiffness = 410f))
            }
        }
        if (displayed.isNotEmpty()) {
            val scheme = MaterialTheme.colorScheme
            val mine = displayed.any { it.own }
            Surface(
                modifier = Modifier.testTag("reaction-badge").graphicsLayer {
                    transformOrigin = TransformOrigin(.5f, 0f)
                    alpha = pop.value.coerceIn(0f, 1f)
                    scaleX = pop.value
                    scaleY = pop.value
                    rotationZ = (1f - pop.value) * if (own) -14f else 14f
                },
                shape = CircleShape, shadowElevation = 2.dp,
                color = if (mine) scheme.secondaryContainer else scheme.surfaceContainerHigh,
                border = BorderStroke(1.5.dp, scheme.surface),
            ) {
                Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    val counts = displayed.groupingBy { it.emoji }.eachCount()
                    counts.entries.take(3).forEach { (emoji, count) ->
                        Text(emoji, fontSize = 16.sp, lineHeight = 20.sp)
                        if (count > 1) Text(count.toString(), style = MaterialTheme.typography.labelMedium)
                    }
                    if (counts.size > 3) Text("+${counts.values.drop(3).sum()}", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}
