@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.ghost.nearbyim.next

import android.Manifest
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.media.MediaMetadataRetriever
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import android.media.MediaRecorder
import android.net.Uri
import android.os.SystemClock
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.ghost.nearbyim.MainActivity
import dev.ghost.nearbyim.R
import dev.ghost.nearbyim.core.AttachmentRecord
import java.io.File
import kotlinx.coroutines.*

@Composable
internal fun GeneratedAttachment(host: MainActivity, peer: String, kind: String, dismiss: () -> Unit) {
    val voice = kind == "voice"
    val controller = remember { host.chatController }
    val token = remember { controller?.attachmentSessionToken() }
    val identity = remember { controller?.attachmentSelectionSession(peer) }
    var tree by remember { mutableStateOf<Uri?>(null) }
    var allowed by remember { mutableStateOf(false) }
    var recorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var elapsed by remember { mutableIntStateOf(0) }
    val levels = remember { mutableStateListOf<Float>() }
    var take by remember { mutableIntStateOf(0) }
    var pending by remember { mutableStateOf<File?>(null) }
    var ready by remember { mutableStateOf<Archive?>(null) }
    fun fail() {
        host.showNotice(host.getString(if (voice) R.string.next_voice_error else R.string.next_folder_error))
        dismiss()
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) allowed = true else fail()
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
        if (it == null) dismiss() else tree = it
    }
    LaunchedEffect(Unit) {
        if (identity == null) { host.showNotice(host.text("notConnected")); dismiss() }
        else if (!voice) picker.launch(null)
        else if (host.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) allowed = true
        else permission.launch(Manifest.permission.RECORD_AUDIO)
    }
    fun stop() {
        val active = recorder ?: return
        recorder = null
        try {
            active.stop()
            ready = Archive("Voice-" + System.currentTimeMillis() + ".m4a",1)
        } catch (_: RuntimeException) { fail() }
        finally { active.release() }
    }
    DisposableEffect(Unit) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && recorder != null) {
                recorder?.release()
                recorder = null
                dismiss()
            }
        }
        host.lifecycle.addObserver(observer)
        onDispose {
            host.lifecycle.removeObserver(observer)
            recorder?.release()
            pending?.delete()
        }
    }
    LaunchedEffect(allowed,tree,take) {
        if (!allowed && tree == null) return@LaunchedEffect
        try {
            val file = File.createTempFile("outgoing-",if (voice) ".m4a" else ".zip",host.cacheDir)
            pending = file
            if (voice) {
                @Suppress("DEPRECATION")
                val active = MediaRecorder()
                recorder = active
                active.setAudioSource(MediaRecorder.AudioSource.MIC)
                active.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                active.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                active.setAudioSamplingRate(44100)
                active.setAudioEncodingBitRate(64000)
                active.setOutputFile(file.absolutePath)
                active.prepare()
                active.start()
                val start = SystemClock.elapsedRealtime()
                while (recorder != null) {
                    delay(80)
                    if (recorder !== active) break
                    if (levels.size >= 48) levels.removeAt(0)
                    levels.add(kotlin.math.sqrt(active.maxAmplitude.coerceIn(0,32767)/32767f))
                    elapsed = ((SystemClock.elapsedRealtime()-start)/1000).toInt()
                    if (elapsed >= 300) stop()
                }
            } else {
                val selected = requireNotNull(tree)
                ready = withContext(Dispatchers.IO) { archiveTree(host.contentResolver,selected,file) }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { fail() }
    }
    if (!allowed && tree == null) return
    DetailSheet(stringResource(if (voice) R.string.next_voice else R.string.next_folder),dismiss) {
        val info = ready
        Fact(stringResource(R.string.detail_target),host.state.selectedName)
        if (voice) {
            val ink = if (info == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
            Text(clockText(elapsed) + " / 05:00",style = MaterialTheme.typography.headlineMedium,color = ink)
            Canvas(Modifier.fillMaxWidth().height(72.dp)) {
                val step = size.width/48
                repeat(48) { i ->
                    val level = levels.getOrNull(i-48+levels.size) ?: 0f
                    val h = size.height * (.035f + .42f * level)
                    val x = (i+.5f)*step
                    drawLine(ink.copy(alpha=if (level>0) 1f else .24f), Offset(x,center.y-h),
                        Offset(x,center.y+h),step*.55f,StrokeCap.Round)
                }
            }
            if (info == null) LinearWavyProgressIndicator(progress = { elapsed/300f },modifier=Modifier.fillMaxWidth())
            else {
                AudioControl(pending?.absolutePath,host)
                TextButton(onClick = {
                    pending?.delete(); pending=null; elapsed=0; levels.clear(); ready=null; take++
                }) { Text(stringResource(R.string.detail_rerecord)) }
            }
        } else if (info == null) {
            Text(stringResource(R.string.next_packing))
            LinearWavyProgressIndicator(Modifier.fillMaxWidth())
        } else {
            Fact(info.name,stringResource(R.string.next_file_count,info.files))
            Disclosure(stringResource(R.string.detail_tree)) {
                if (info.truncated) Text(stringResource(R.string.detail_first_entries,info.entries.size))
                info.entries.forEach { entry ->
                    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                        AppIcon(if (entry.endsWith('/')) R.drawable.send_folder else R.drawable.outline_description_24)
                        Text(entry,style=MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
        if (info != null) Text(Formatter.formatShortFileSize(host,pending?.length() ?: 0L))
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            TextButton(onClick=dismiss) { Text(t("cancel")) }
            if (voice && info == null) {
                Button(enabled=elapsed>=1,onClick={stop()},colors=ButtonDefaults.buttonColors(
                    containerColor=MaterialTheme.colorScheme.error,contentColor=MaterialTheme.colorScheme.onError)) {
                    Text(stringResource(R.string.next_stop_recording))
                }
            } else {
                Button(enabled=info!=null,onClick={
                    val file = pending
                    if (file == null || info == null || token == null || controller == null || identity == null ||
                        host.chatController !== controller || controller.attachmentSelectionSession(peer) != identity) {
                        host.showNotice(host.text("notConnected"))
                    } else {
                        pending = null
                        controller.sendGenerated(peer,token,identity,file,info.name,if (voice) "audio/mp4" else "application/zip")
                    }
                    dismiss()
                }) { Text(t("send")) }
            }
        }
    }
}

private fun clockText(seconds: Int) = "%02d:%02d".format(seconds/60,seconds%60)

@Composable
internal fun VoicePlayer(host: MainActivity, peer: String, record: AttachmentRecord) {
    val controller = host.chatController
    var path by remember(peer,record.info.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(peer,record.info.id,controller) {
        val future = controller?.attachmentPath(peer,record) ?: return@LaunchedEffect
        try { path = withContext(Dispatchers.IO) { future.get().toString() } }
        catch (_: java.util.concurrent.ExecutionException) { path = null }
    }
    AudioControl(path, host, onAccent = record.outgoing)
}

@Composable
private fun AudioControl(path: String?, host: MainActivity, onAccent: Boolean = false) {
    var player by remember(path) { mutableStateOf<MediaPlayer?>(null) }
    var duration by remember(path) { mutableIntStateOf(0) }
    var position by remember(path) { mutableIntStateOf(0) }
    var prepared by remember(path) { mutableStateOf(false) }
    var playing by remember(path) { mutableStateOf(false) }
    LaunchedEffect(path) {
        if (path == null) return@LaunchedEffect
        val length = withContext(Dispatchers.IO) {
            runCatching {
                val reader = MediaMetadataRetriever()
                try {
                    reader.setDataSource(path)
                    reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toIntOrNull()
                } finally { reader.release() }
            }.getOrNull()
        }
        if (length != null && player == null) duration = length
    }
    fun release() {
        player?.release()
        player = null
        prepared = false
        playing = false
        position = 0
    }
    DisposableEffect(path) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) release() }
        host.lifecycle.addObserver(observer)
        onDispose { host.lifecycle.removeObserver(observer); release() }
    }
    LaunchedEffect(playing) {
        while (playing) {
            if (!playing) break
            position = player?.currentPosition ?: 0
            delay(200)
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        val wave = if (onAccent) LocalContentColor.current else MaterialTheme.colorScheme.primary
        FilledIconButton(colors = IconButtonDefaults.filledIconButtonColors(
            containerColor=wave,contentColor=wave.contrastingInk()),
            enabled = path != null && (player == null || prepared),onClick = {
            try {
                val audio = player
                if (audio == null) {
                    val next = MediaPlayer()
                    player = next
                    next.setOnPreparedListener {
                        if (player === it) {
                            prepared = true
                            duration = it.duration
                            it.start()
                            playing = true
                        }
                    }
                    next.setOnCompletionListener { if (player === it) release() }
                    next.setOnErrorListener { _,_,_ -> release(); host.showNotice(host.text("attachmentFailed")); true }
                    next.setDataSource(requireNotNull(path))
                    next.prepareAsync()
                } else {
                    if (playing) { position = audio.currentPosition; audio.pause() } else audio.start()
                    playing = !playing
                }
            } catch (_: Exception) { release(); host.showNotice(host.text("attachmentFailed")) }
        }) {
            AppIcon(if (playing) R.drawable.voice_pause else R.drawable.voice_play,
                stringResource(if (playing) R.string.next_pause_audio else R.string.next_play_audio))
        }
        Column(Modifier.weight(1f).padding(start=10.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            val length = if (duration > 0) clockText((duration+999)/1000) else "–:––"
            Text(if (player == null) length else clockText(position/1000)+" / "+length,
                style=MaterialTheme.typography.labelLarge)
            LinearWavyProgressIndicator(progress = { position.toFloat()/duration.coerceAtLeast(1) },
                color = wave, trackColor = wave.copy(alpha = .25f), modifier = Modifier.fillMaxWidth())
        }
    }
}
