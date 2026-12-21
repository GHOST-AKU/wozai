@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.ghost.nearbyim

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import dev.ghost.nearbyim.AttachmentLocations.Availability
import dev.ghost.nearbyim.AttachmentLocations.Kind
import dev.ghost.nearbyim.core.AttachmentDirectoryStore.State as FolderState
import dev.ghost.nearbyim.core.AttachmentRecord
import dev.ghost.nearbyim.core.PhotoExportStore.State as PhotoState
import dev.ghost.nearbyim.next.t
import java.io.IOException

internal fun locationDescription(location: AttachmentLocations.Location): String = when (location.availability()) {
    Availability.MISSING -> "attachmentLocationMissing"
    Availability.ACCESS_LOST -> "attachmentLocationAccessLost"
    Availability.UNAVAILABLE -> "attachmentLocationUnavailable"
    Availability.AVAILABLE -> when (location.kind()) {
        Kind.DOCUMENT -> "attachmentLocationDocument"
        Kind.GALLERY -> "attachmentLocationGallery"
        Kind.APP_PRIVATE -> "attachmentLocationPrivate"
    }
}

@Composable
internal fun SavedLocationDialog(host: MainActivity, peer: String, record: AttachmentRecord, dismiss: () -> Unit) {
    val controller = host.chatController
    var result by remember(controller, peer, record.info.id) { mutableStateOf<AttachmentLocations.Location?>(null) }
    DisposableEffect(controller, peer, record.info.id) {
        var active = true
        if (controller == null) dismiss()
        else controller.attachmentLocation(peer, record).whenComplete { location, error ->
            host.runOnUiThread {
                if (!active || host.isDestroyed) return@runOnUiThread
                if (controller.selectedId != peer || host.chatController !== controller) dismiss()
                else if (error != null) {
                    host.showNotice(host.text("attachmentLocationUnavailable"))
                    dismiss()
                } else result = location
            }
        }
        onDispose { active = false }
    }
    fun open(intent: Intent) {
        dismiss()
        try {
            if (intent.action == Intent.ACTION_OPEN_DOCUMENT) host.browseSavedLocation(intent)
            else host.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            host.showNotice(host.text("attachmentLocationUnavailable"))
        } catch (_: SecurityException) {
            host.showNotice(host.text("attachmentLocationUnavailable"))
        }
    }
    AlertDialog(onDismissRequest = dismiss, title = { Text(t("attachmentLocationTitle")) },
        confirmButton = { TextButton(onClick = dismiss) { Text(t("close")) } },
        text = {
            val location = result
            if (location == null) LoadingIndicator()
            else Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(location.displayName())
                Text(t(locationDescription(location)))
                AttachmentLocations.browseIntent(location)?.let { browse ->
                    TextButton(onClick = { open(browse) }) { Text(t("attachmentBrowseSaved")) }
                }
                if (record.info.mime.startsWith("image/") || record.info.canOpenExternally()) {
                    AttachmentLocations.openSavedIntent(location, record.info.mime)?.let { saved ->
                        TextButton(onClick = { open(saved) }) { Text(t("attachmentOpenSaved")) }
                    }
                    TextButton(onClick = { dismiss(); host.openAttachment(record) }) { Text(t("attachmentViewOriginal")) }
                }
                TextButton(onClick = { dismiss(); host.saveAttachment(record) }) {
                    Text(t(if (location.availability() == Availability.AVAILABLE) "attachmentSaveAs" else "attachmentSaveAgain"))
                }
            }
        })
}

@Composable
internal fun AttachmentSaveStatus(host: MainActivity, peer: String, record: AttachmentRecord) {
    val id = record.info.id
    if (record.info.mime.startsWith("image/")) {
        var photo by remember(peer, id) { mutableStateOf<PhotoState?>(null) }
        DisposableEffect(host, peer, id) {
            val gallery = try { GalleryPublisher.get(host) } catch (_: IOException) { null }
            val listener = GalleryPublisher.Listener { owner, file ->
                if (owner == peer && file == id) photo = gallery?.cached(peer, record)?.state()
            }
            gallery?.listen(listener)
            photo = gallery?.cached(peer, record)?.state()
            if (photo == null) gallery?.inspect(peer, record)
            onDispose { gallery?.unlisten(listener) }
        }
        val label = when (photo) {
            PhotoState.SAVED -> "gallerySaved"
            PhotoState.PENDING, PhotoState.COPIED -> "gallerySaving"
            PhotoState.FAILED -> "gallerySaveFailed"
            else -> null
        }
        if (label != null) Text(t(label), style = MaterialTheme.typography.labelSmall)
    }
    if (record.outgoing) return
    val locations = remember(host) { try { AttachmentLocations.get(host) } catch (_: IOException) { null } } ?: return
    var folder by remember(peer, id) { mutableStateOf<AttachmentLocations.SaveStatus?>(null) }
    DisposableEffect(locations, peer, id) {
        val listener = AttachmentLocations.Listener { owner, file ->
            if (owner == peer && file == id) folder = locations.savedStatus(peer, record)
        }
        locations.listen(listener)
        folder = locations.savedStatus(peer, record)
        if (folder == null) locations.inspectReceived(peer, record)
        onDispose { locations.unlisten(listener) }
    }
    val state = folder?.state()
    val status = when (state) {
        FolderState.SAVED -> "receiveFolderSaved"
        FolderState.PENDING, FolderState.COPIED -> "receiveFolderSaving"
        FolderState.FAILED, FolderState.MISSING -> "receiveFolderFailed"
        null -> null
    }
    if (status != null) Text(t(status), style = MaterialTheme.typography.labelSmall)
    if (state == FolderState.MISSING || state == FolderState.FAILED ||
        (folder != null && state == null && locations.directory() != null)) {
        TextButton(onClick = {
            if (locations.directory() == null) host.chooseFolder()
            else locations.saveReceived(peer, record, true).whenComplete { _, error ->
                if (error != null) host.runOnUiThread { host.showNotice(host.text("receiveFolderUnavailable")) }
            }
        }) { Text(t(if (state == null) "receiveFolderSave" else "receiveFolderRetry")) }
    }
}
