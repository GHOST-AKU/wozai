package dev.ghost.nearbyim.next

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import dev.ghost.nearbyim.mesh.MeshClient
import dev.ghost.nearbyim.mesh.MeshSnapshot
import java.io.Serializable
import kotlinx.coroutines.flow.collect

internal data class MeshSubmission(val request: String, val body: String, val quote: String? = null) : Serializable

/** Returns null while waiting. Core acceptance clears only the draft that was submitted. */
internal fun resolvedMeshDraft(draft: String, submitted: MeshSubmission, snapshot: MeshSnapshot): String? = when {
    snapshot.messages.any { it.own && it.sendRequest == submitted.request } ->
        if (draft == submitted.body) "" else draft
    snapshot.rejectedRequest == submitted.request || (!snapshot.running && !snapshot.starting) -> draft
    else -> null
}

/** Owned by the navigation root so a temporary page change cannot discard a send in progress. */
internal class MeshComposer(
    text: MutableState<String>,
    pending: MutableState<MeshSubmission?>,
    reply: MutableState<String?>,
) {
    var text by text
    var pending by pending
    var reply by reply
    val deleted = mutableStateListOf<String>()
}

@Composable
internal fun rememberMeshComposer(): MeshComposer {
    val text = rememberSaveable { mutableStateOf("") }
    val pending = key("mesh-send-request") {
        rememberSaveable { mutableStateOf<MeshSubmission?>(null) }
    }
    val reply = rememberSaveable { mutableStateOf<String?>(null) }
    val composer = remember(text, pending, reply) { MeshComposer(text, pending, reply) }
    LaunchedEffect(composer) {
        MeshClient.state.collect { snapshot ->
            val retained = snapshot.messages.mapTo(HashSet()) { it.id }
            composer.deleted.retainAll(retained)
            val submission = composer.pending ?: return@collect
            val resolved = resolvedMeshDraft(composer.text, submission, snapshot) ?: return@collect
            if (resolved.isEmpty() && composer.reply == submission.quote &&
                snapshot.messages.any { it.sendRequest == submission.request }) composer.reply = null
            composer.text = resolved
            composer.pending = null
        }
    }
    return composer
}
