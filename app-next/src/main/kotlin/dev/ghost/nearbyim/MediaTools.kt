@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.ghost.nearbyim

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.RectF
import android.net.Uri
import android.os.*
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import dev.ghost.nearbyim.core.*
import dev.ghost.nearbyim.next.*
import kotlinx.coroutines.*

private fun NextToolActivity.notifyUser(key: String) {
    if (!isDestroyed && !isFinishing) Toast.makeText(this, AndroidText.get(this,key),Toast.LENGTH_SHORT).show()
}

// Keep the center in source pixels so rotation and density changes preserve the crop.
@Composable
private fun Zoomable(bitmap: Bitmap, crop: Boolean, modifier: Modifier, prepare: ((RectF) -> Unit)? = null) {
    var size by remember { mutableStateOf(IntSize.Zero) }
    val w = bitmap.width.toFloat()
    val h = bitmap.height.toFloat()
    var x by rememberSaveable { mutableFloatStateOf(w/2) }
    var y by rememberSaveable { mutableFloatStateOf(h/2) }
    var zoom by rememberSaveable { mutableFloatStateOf(1f) }
    val fit = if (crop) maxOf(size.width/w,size.height/h) else minOf(size.width/w,size.height/h)
    val scale = (fit * zoom).coerceAtLeast(.00001f)
    val halfW = minOf(w/2, size.width/(2*scale))
    val halfH = minOf(h/2, size.height/(2*scale))
    val cx = x.coerceIn(halfW,w-halfW)
    val cy = y.coerceIn(halfH,h-halfH)
    fun reset() { x=w/2; y=h/2; zoom=1f }
    fun transform(focus: Offset, pan: Offset, factor: Float) {
        if (fit <= 0) return
        val old = fit*zoom
        zoom = (zoom*factor).coerceIn(1f,8f)
        val next = fit*zoom
        fun move(value: Float, length: Float, pixels: Int, at: Float, delta: Float): Float {
            val before = minOf(length/2,pixels/(2*old))
            val after = minOf(length/2,pixels/(2*next))
            return (value.coerceIn(before,length-before) + (at-pixels/2f)*(1/old-1/next) - delta/next)
                .coerceIn(after,length-after)
        }
        x = move(x,w,size.width,focus.x,pan.x)
        y = move(y,h,size.height,focus.y,pan.y)
    }
    val center = Offset(size.width/2f,size.height/2f)
    Box(modifier.clipToBounds().onSizeChanged { size=it }
        .pointerInput(bitmap,size) { detectTransformGestures { c,p,z,_ -> transform(c,p,z) } }
        .pointerInput(bitmap,size) { detectTapGestures(onDoubleTap = {
            if (zoom > 1f) reset() else transform(it,Offset.Zero,2.5f)
        }) }) {
        val hint = t(if (crop) "avatarCrop" else "photoZoomHint")
        val paint = remember { android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG) }
        Canvas(Modifier.fillMaxSize().semantics { contentDescription = hint }) {
            drawIntoCanvas { canvas ->
                val dest = RectF(center.x-cx*scale, center.y-cy*scale,
                    center.x+(w-cx)*scale, center.y+(h-cy)*scale)
                canvas.nativeCanvas.drawBitmap(bitmap,null,dest,paint)
            }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { transform(center,Offset.Zero,.75f) }, enabled = zoom>1) {
            AppIcon(R.drawable.outline_zoom_out_24,t("photoZoomOut"))
        }
        TextButton(onClick = ::reset) { Text(if (crop) t("avatarResetCrop") else "${(zoom*100).toInt()}%") }
        IconButton(onClick = { transform(center,Offset.Zero,1.4f) }, enabled = zoom<8) {
            AppIcon(R.drawable.outline_zoom_in_24,t("photoZoomIn"))
        }
    }
    if (prepare != null) Button(enabled = halfW>0 && halfH>0, onClick = {
        prepare(RectF(cx-halfW,cy-halfH,cx+halfW,cy+halfH))
    }) { Text(t("avatarUseCrop")) }
}

class AvatarActivity : NextToolActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setToolContent { Editor() }
    }

    @Composable private fun Editor() {
        var root by remember { mutableStateOf<String?>(null) }
        var store by remember { mutableStateOf<AvatarStore?>(null) }
        var revision by remember { mutableLongStateOf(0L) }
        var source by rememberSaveable { mutableStateOf<Uri?>(null) }
        var bitmap by remember { mutableStateOf<Bitmap?>(null) }
        var preview by remember { mutableStateOf<Pair<ByteArray,Bitmap>?>(null) }
        var busy by remember { mutableStateOf(true) }
        var error by remember { mutableStateOf<String?>(null) }
        val scope = rememberCoroutineScope()
        val crops = rememberSaveableStateHolder()
        var committing by remember { mutableStateOf(false) }
        val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
            if (uri != null) {
                if (source != uri) {
                    crops.removeState("crop")
                    bitmap=null
                }
                preview=null
                source=uri
            }
        }
        fun failure() { busy=false; error="avatarUnavailable" }
        LaunchedEffect(Unit) {
            try {
                val data = withContext(Dispatchers.IO) {
                    val key = AndroidIdentity.load().publicKey()
                    val target = AvatarStore(filesDir.canonicalFile.toPath().resolve("avatars"),key)
                    Triple(key,target,target.snapshot().profile().revision)
                }
                root=data.first; store=data.second; revision=data.third; busy=false
            } catch (e: CancellationException) { throw e } catch (_: Exception) { failure() }
        }
        LaunchedEffect(source,store) {
            val uri = source ?: return@LaunchedEffect
            if (store == null) return@LaunchedEffect
            bitmap=null; busy=true; error=null
            try {
                bitmap=runInterruptible(Dispatchers.IO) { AvatarImages.decode(contentResolver,uri) }
                busy=false
            } catch (e: CancellationException) { throw e } catch (_: Exception) { failure() }
              catch (_: OutOfMemoryError) { failure() }
        }
        fun commit(bytes: ByteArray?) {
            val target = store ?: return
            val key = root ?: return
            if (busy) return
            committing=true
            busy=true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        if (target.snapshot().profile().revision != revision) throw ConcurrentModificationException()
                        if (bytes == null) target.reset(revision) else target.save(revision,bytes)
                        AndroidAvatars.get(this@AvatarActivity).committed(key)
                    }
                    notifyUser("avatarSaved"); setResult(RESULT_OK); finish()
                } catch (e: CancellationException) { throw e }
                  catch (_: ConcurrentModificationException) { notifyUser("avatarChanged"); finish() }
                  catch (_: Exception) { busy=false; committing=false; error="avatarSaveFailed" }
            }
        }
        val saved = preview
        val image = bitmap
        BackHandler(committing || saved != null) { if (!committing) preview=null }
        Scaffold(topBar = { TopAppBar(title={ Text(t("avatarTitle")) }, navigationIcon={
            IconButton(enabled=!committing,onClick={ if (saved != null) preview=null else finish() }) { AppIcon(R.drawable.outline_arrow_back_24,t("cancel")) }
        }) }) { padding ->
            Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
                horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(14.dp)) {
                if (busy) LoadingIndicator()
                error?.let { Text(t(it),color=MaterialTheme.colorScheme.error) }
                if (saved != null) {
                    Text(t("avatarPreview"),style=MaterialTheme.typography.titleLarge)
                    Image(saved.second.asImageBitmap(),t("avatarPreview"),Modifier.size(224.dp).clip(CircleShape))
                    Button(onClick={commit(saved.first)},enabled=!busy) { Text(t("avatarSave")) }
                    TextButton(onClick={preview=null},enabled=!busy) { Text(t("avatarEditCrop")) }
                } else if (image != null) crops.SaveableStateProvider("crop") {
                    Text(t("avatarCropHint"),style=MaterialTheme.typography.bodyMedium)
                    Zoomable(image,true,Modifier.widthIn(max=400.dp).fillMaxWidth().aspectRatio(1f)) { square ->
                        if (!busy) scope.launch {
                            busy=true; error=null
                            try {
                                preview=runInterruptible(Dispatchers.Default) {
                                    val png=AvatarImages.encodeCrop(image,square)
                                    png to AvatarImages.preview(png)
                                }
                            } catch (e: CancellationException) { throw e } catch (_: Exception) { failure() }
                              catch (_: OutOfMemoryError) { failure() }
                            finally { busy=false }
                        }
                    }
                } else if (root != null) {
                    DeviceAvatar(root,t("avatar"),Modifier.size(132.dp),large=true)
                    Text(t("avatarSavedOnDevice"),color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
                FilledTonalButton(enabled=!busy && store!=null,onClick={
                    try { picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) }
                    catch (_: RuntimeException) { failure() }
                }) { Text(t("avatarChoose")) }
                TextButton(enabled=!busy && store!=null,onClick={commit(null)}) { Text(t("avatarDefault")) }
            }
        }
    }
}

class PhotoActivity : NextToolActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.data
        val peer = intent.getStringExtra("peer")
        val record = try {
            require(uri != null && uri.scheme=="content" && uri.authority=="$packageName.attachments")
            require(peer != null && peer.matches(Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")))
            val item = AttachmentRecord.decode(requireNotNull(intent.getStringExtra("record")))
            AttachmentExportStore.requireComplete(item)
            val file = AttachmentTransfer.file(filesDir.toPath().resolve("attachments").resolve(peer),item.info,item.outgoing)
            require(uri.pathSegments == listOf(peer,file.fileName.toString()))
            item
        } catch (_: Exception) { notifyUser("photoUnavailable"); finish(); return }
        setToolContent { Viewer(requireNotNull(uri),requireNotNull(peer),record) }
    }

    @Composable private fun Viewer(uri: Uri, peer: String, record: AttachmentRecord) {
        var menu by remember { mutableStateOf(false) }
        var image by remember { mutableStateOf<Bitmap?>(null) }
        var failed by remember { mutableStateOf(false) }
        fun gallery() {
            try {
                val original = AttachmentTransfer.file(filesDir.toPath().resolve("attachments").resolve(peer),record.info,record.outgoing)
                GalleryPublisher.get(this).export(peer,record,original,true).whenComplete { _, error ->
                    runOnUiThread { notifyUser(if (error == null) "gallerySaved" else "gallerySaveFailed") }
                }
            } catch (_: Exception) { notifyUser("gallerySaveFailed") }
        }
        val permission = rememberLauncherForActivityResult(RequestPermission()) {
            if (it) gallery() else notifyUser("gallerySavePermission")
        }
        val export = rememberLauncherForActivityResult(StartActivityForResult()) { result ->
            val data = result.data ?: return@rememberLauncherForActivityResult
            val target = data.data ?: return@rememberLauncherForActivityResult
            if (result.resultCode == RESULT_OK) try {
                AttachmentLocations.get(this).export(peer,record,target,data.flags).whenComplete { _,error ->
                    if (error != null) runOnUiThread { notifyUser("attachmentFailed") }
                }
            } catch (_: Exception) { notifyUser("attachmentFailed") }
        }
        LaunchedEffect(uri) {
            try { image=runInterruptible(Dispatchers.IO) { PhotoDecoder.decode(contentResolver,uri,2048) } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { failed=true }
            catch (_: OutOfMemoryError) { failed=true }
        }
        Scaffold(topBar={ TopAppBar(title={
            Text(AttachmentInfo.displayName(record.info.name),maxLines=1,overflow=TextOverflow.Ellipsis)
        },navigationIcon={
            IconButton(onClick={finish()}) { AppIcon(R.drawable.outline_arrow_back_24,t("backToChats")) }
        },actions={
            Box {
                FilledTonalIconButton(onClick={menu=true}) { AppIcon(R.drawable.outline_file_download_24,t("gallerySave")) }
                DropdownMenu(menu,{menu=false}) {
                    DropdownMenuItem(text={Text(t("gallerySave"))},onClick={
                        menu=false
                        val write = Manifest.permission.WRITE_EXTERNAL_STORAGE
                        if (Build.VERSION.SDK_INT <= 28 && checkSelfPermission(write)!=PackageManager.PERMISSION_GRANTED)
                            permission.launch(write) else gallery()
                    })
                    DropdownMenuItem(text={Text(t("attachmentSaveAs"))},onClick={
                        menu=false
                        try {
                            export.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                                .setType(record.info.mime).putExtra(Intent.EXTRA_TITLE,AttachmentInfo.safeName(record.info.name)))
                        } catch (_: RuntimeException) { notifyUser("attachmentFailed") }
                    })
                }
            }
        }) }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding),horizontalAlignment=Alignment.CenterHorizontally,
                verticalArrangement=Arrangement.Center) {
                val photo=image
                if (photo!=null) {
                    Zoomable(photo,false,Modifier.fillMaxWidth().weight(1f))
                    Text(t("photoZoomHint"),Modifier.padding(bottom=12.dp),style=MaterialTheme.typography.bodySmall)
                } else if (failed) Text(t("photoUnavailable")) else LoadingIndicator()
            }
        }
    }
}

// AndroidX selects the system picker, backport or document provider without broad storage access.
class GalleryActivity : NextToolActivity() {
    private val picker = registerForActivityResult(PickMultipleVisualMedia(AttachmentBatchQueue.MAX_PENDING)) { uris ->
        if (uris.size > AttachmentBatchQueue.MAX_PENDING) notifyUser("attachmentFailed")
        else if (uris.isNotEmpty()) setResult(RESULT_OK,AttachmentSelection.result(uris))
        finish()
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) try { picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) }
        catch (_: RuntimeException) { notifyUser("attachmentFailed"); finish() }
    }
}
