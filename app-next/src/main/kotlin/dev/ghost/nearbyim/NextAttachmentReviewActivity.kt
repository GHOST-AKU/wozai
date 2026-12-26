package dev.ghost.nearbyim

import android.content.ContentResolver
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ghost.nearbyim.next.AppIcon
import dev.ghost.nearbyim.next.t
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

class NextAttachmentReviewActivity : NextToolActivity() {
    private val selected = mutableStateListOf<Uri>()
    private var details by mutableStateOf<Map<Uri, FileDetails>>(emptyMap())
    private lateinit var thumbnails: SelectionThumbnails

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val initial = try {
            if (savedInstanceState == null) AttachmentSelection.from(intent)
            else AttachmentSelection.from(AttachmentSelection.result(
                savedInstanceState.getParcelableArrayList<Uri>(AttachmentSelection.URIS).orEmpty()))
        } catch (_: IllegalArgumentException) {
            finish()
            return
        }
        if (initial.isEmpty() && savedInstanceState == null) {
            finish()
            return
        }
        selected.addAll(initial)
        thumbnails = SelectionThumbnails(applicationContext)
        setToolContent {
            LaunchedEffect(Unit) {
                details = withContext(Dispatchers.IO) {
                    initial.associateWith { uri ->
                        ensureActive()
                        readDetails(contentResolver, uri)
                    }
                }
            }
            ReviewPage(intent.getStringExtra(RECIPIENT).orEmpty())
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putParcelableArrayList(AttachmentSelection.URIS, ArrayList(selected))
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        if (::thumbnails.isInitialized) thumbnails.close()
        super.onDestroy()
    }

    private fun move(uri: Uri, by: Int) {
        val from = selected.indexOf(uri)
        val to = from + by
        if (from >= 0 && to in selected.indices) {
            selected.removeAt(from)
            selected.add(to, uri)
        }
    }

    private fun confirm() {
        if (selected.isEmpty() || isFinishing) return
        setResult(RESULT_OK, AttachmentSelection.result(selected.toList()))
        finish()
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun ReviewPage(recipient: String) {
        Scaffold(Modifier.fillMaxSize().testTag("next-attachment-review"), contentWindowInsets = WindowInsets(0),
            topBar = {
                TopAppBar(title = { Text(t("attachmentPreview")) }, windowInsets = WindowInsets(0),
                    navigationIcon = { IconButton(onClick = ::finish) { AppIcon(R.drawable.outline_arrow_back_24, t("cancel")) } })
            },
            bottomBar = {
                Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), contentAlignment = Alignment.Center) {
                        Button(onClick = ::confirm, enabled = selected.isNotEmpty(),
                            modifier = Modifier.widthIn(max = 600.dp).fillMaxWidth().heightIn(min = 48.dp)) {
                            AppIcon(R.drawable.outline_send_24)
                            Spacer(Modifier.width(8.dp))
                            Text(t("send"))
                        }
                    }
                }
            }) { inset ->
            Box(Modifier.fillMaxSize().padding(inset), contentAlignment = Alignment.TopCenter) {
                LazyColumn(Modifier.widthIn(max = 640.dp).fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    item {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            if (recipient.isNotBlank()) {
                                Text(stringResource(R.string.next_attachment_to, recipient), style = MaterialTheme.typography.titleMedium)
                            }
                            Text(if (selected.isEmpty()) stringResource(R.string.next_attachment_empty)
                                else t("attachmentSelectionCount", selected.size), style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    itemsIndexed(selected, key = { _, uri -> uri.toString() }) { index, uri ->
                        val file = details[uri]
                        AttachmentRow(uri, file, canMoveUp = index > 0, canMoveDown = index < selected.lastIndex,
                            onMove = { move(uri, it) }, onRemove = { selected.remove(uri) })
                    }
                }
            }
        }
    }

    @Composable
    private fun AttachmentRow(uri: Uri, file: FileDetails?, canMoveUp: Boolean, canMoveDown: Boolean,
                              onMove: (Int) -> Unit, onRemove: () -> Unit) {
        var menu by rememberSaveable { mutableStateOf(false) }
        val name = file?.name ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: t("attachments")
        ListItem(
            headlineContent = { Text(name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            supportingContent = { Text(file?.size?.let { Formatter.formatShortFileSize(this, it) } ?: t("attachmentUnknownSize")) },
            leadingContent = { AttachmentThumbnail(uri, file?.tryImage ?: true) },
            trailingContent = {
                Box {
                    IconButton(onClick = { menu = true }) { AppIcon(R.drawable.outline_more_vert_24, t("more")) }
                    DropdownMenu(menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text(t("attachmentMoveUp")) }, enabled = canMoveUp,
                            onClick = { menu = false; onMove(-1) })
                        DropdownMenuItem(text = { Text(t("attachmentMoveDown")) }, enabled = canMoveDown,
                            onClick = { menu = false; onMove(1) })
                        DropdownMenuItem(text = { Text(t("attachmentRemove")) },
                            onClick = { menu = false; onRemove() })
                    }
                }
            },
        )
    }

    @Composable
    private fun AttachmentThumbnail(uri: Uri, tryImage: Boolean) {
        var bitmap by remember(uri) { mutableStateOf<Bitmap?>(null) }
        if (tryImage) DisposableEffect(uri) {
            val subscription = thumbnails.bind(uri) { bitmap = it }
            onDispose { subscription.close() }
        }
        Surface(Modifier.size(52.dp), shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            val image = bitmap
            if (image == null) {
                Box(contentAlignment = Alignment.Center) { AppIcon(R.drawable.outline_description_24) }
            } else {
                Image(image.asImageBitmap(), contentDescription = null, modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop)
            }
        }
    }

    internal companion object { const val RECIPIENT = "recipient" }
}

private data class FileDetails(val name: String?, val size: Long?, val tryImage: Boolean)

private fun readDetails(resolver: ContentResolver, uri: Uri): FileDetails {
    val type = runCatching { resolver.getType(uri) }.getOrNull()
    val tryImage = type == null || type == "application/octet-stream" || type.startsWith("image/")
    val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
    return runCatching {
        resolver.query(uri, columns, null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val name = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val size = cursor.getColumnIndex(OpenableColumns.SIZE)
            val visibleName = if (name >= 0) cursor.getString(name)?.filterNot { it.isISOControl() }?.take(255)?.takeIf { it.isNotBlank() }
                else null
            FileDetails(visibleName,
                if (size >= 0 && !cursor.isNull(size)) cursor.getLong(size).takeIf { it >= 0 } else null,
                tryImage)
        }
    }.getOrNull() ?: FileDetails(null, null, tryImage)
}
