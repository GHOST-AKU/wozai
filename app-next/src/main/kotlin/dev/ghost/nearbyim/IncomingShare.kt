package dev.ghost.nearbyim

import android.content.Intent
import android.net.Uri
import dev.ghost.nearbyim.core.AttachmentBatchQueue
import dev.ghost.nearbyim.core.TextLimits

internal data class IncomingShare(val text: String, val files: List<Uri>, val recipient: String? = null)

@Suppress("DEPRECATION")
internal fun incomingShare(intent: Intent, packageName: String): IncomingShare? {
    if (intent.action != Intent.ACTION_SEND && intent.action != Intent.ACTION_SEND_MULTIPLE) return null
    val files = linkedSetOf<Uri>()
    fun add(uri: Uri) {
        require(uri.scheme == "content" && !uri.authority.isNullOrBlank() &&
            uri.authority?.substringAfterLast('@') != "$packageName.attachments" && uri.toString().length <= 2048)
        files.add(uri)
        require(files.size <= AttachmentBatchQueue.MAX_PENDING)
    }
    if (intent.hasExtra(Intent.EXTRA_STREAM)) {
        if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
            requireNotNull(intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)).forEach(::add)
        } else add(requireNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)))
    }
    var text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()
    intent.clipData?.let { clip ->
        require(clip.itemCount <= AttachmentBatchQueue.MAX_PENDING)
        for (index in 0 until clip.itemCount) {
            val item = clip.getItemAt(index)
            item.uri?.let(::add)
            if (text.isBlank() && item.text != null) text = item.text.toString()
        }
    }
    require(files.isNotEmpty() || text.isNotBlank())
    require(TextLimits.utf8Bytes(text) in 0..TextLimits.DRAFT_BYTES)
    return IncomingShare(text, files.toList())
}
