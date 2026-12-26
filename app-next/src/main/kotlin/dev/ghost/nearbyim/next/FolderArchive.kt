package dev.ghost.nearbyim.next

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import dev.ghost.nearbyim.core.TransferLimits
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

internal data class Archive(val name: String, val files: Int, val entries: List<String> = emptyList(), val truncated: Boolean = false)

// Read only the granted tree. Reject ambiguous names, duplicate paths and incomplete listings.
internal suspend fun archiveTree(resolver: ContentResolver, tree: Uri, output: File): Archive {
    val root = DocumentsContract.getTreeDocumentId(tree)
    val rootUri = DocumentsContract.buildDocumentUriUsingTree(tree,root)
    fun safe(name: String): String {
        require(name.isNotBlank() && name != "." && name != ".." && name.none {
            it == '/' || it == '\\' || it == ':' || it.isISOControl()
        })
        return name
    }
    val title = resolver.query(rootUri,arrayOf(Document.COLUMN_DISPLAY_NAME),null,null,null)!!.use {
        check(it.moveToFirst())
        safe(it.getString(0))
    }
    val entries = mutableListOf<String>()
    var truncated = false
    val seen = hashSetOf<String>()
    var count = 0
    var total = 0L
    val buffer = ByteArray(64 * 1024)
    ZipOutputStream(output.outputStream().buffered()).use { zip ->
        zip.setLevel(1)
        suspend fun add(id: String, path: String, depth: Int) {
            coroutineContext.ensureActive()
            require(depth <= 64 && seen.add(id))
            zip.putNextEntry(ZipEntry(path))
            zip.closeEntry()
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree,id)
            val columns = arrayOf(Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,Document.COLUMN_MIME_TYPE,Document.COLUMN_SIZE)
            resolver.query(children,columns,null,null,null)!!.use { rows ->
                check(!rows.extras.getBoolean(DocumentsContract.EXTRA_LOADING) && rows.extras.getString(DocumentsContract.EXTRA_ERROR) == null)
                while (rows.moveToNext()) {
                    coroutineContext.ensureActive()
                    val child = rows.getString(0)
                    val entry = path + safe(rows.getString(1))
                    val directory = rows.getString(2) == Document.MIME_TYPE_DIR
                    if (entries.size < 40) entries.add(entry.substringAfter('/').take(240) + if (directory) "/" else "")
                    else truncated = true
                    if (directory) {
                        add(child,entry+"/",depth+1)
                    } else {
                        zip.putNextEntry(ZipEntry(entry))
                        val uri = DocumentsContract.buildDocumentUriUsingTree(tree,child)
                        var size = 0L
                        resolver.openInputStream(uri)!!.use { stream ->
                            while (true) {
                                coroutineContext.ensureActive()
                                val n = stream.read(buffer)
                                if (n < 0) break
                                size += n
                                total += n
                                require(total <= TransferLimits.MAX_FILE_BYTES && output.length() <= TransferLimits.MAX_FILE_BYTES)
                                if (size % (4*1024*1024) < n) check(output.usableSpace > 64L*1024*1024)
                                zip.write(buffer,0,n)
                            }
                        }
                        check(rows.isNull(3) || rows.getLong(3) < 0 || size == rows.getLong(3))
                        zip.closeEntry()
                        count++
                    }
                }
            }
        }
        add(root,"$title/",0)
    }
    require(output.length() <= TransferLimits.MAX_FILE_BYTES)
    return Archive(title.take(200)+".zip",count,entries,truncated)
}
