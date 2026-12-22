@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.ghost.nearbyim.next

import android.Manifest
import android.content.pm.PackageManager
import android.media.MediaPlayer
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
    LaunchedEffect(allowed,tree) {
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
                    delay(200)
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
    AlertDialog(onDismissRequest = dismiss,
        title = { Text(stringResource(if (voice) R.string.next_voice else R.string.next_folder)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val info = ready
                if (info == null && voice) {
                    Text("●  " + clockText(elapsed) + " / 05:00",style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.error)
                    LinearWavyProgressIndicator(progress = { elapsed/300f }, modifier = Modifier.fillMaxWidth())
                } else if (info == null) {
                    Text(stringResource(R.string.next_packing))
                    LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                } else {
                    if (voice) AudioControl(pending?.absolutePath, host)
                    else {
                        Text(info.name)
                        Text(stringResource(R.string.next_file_count,info.files))
                    }
                    Text(Formatter.formatShortFileSize(host,pending?.length() ?: 0L))
                    Text(host.state.selectedName, style = MaterialTheme.typography.labelLarge)
                }
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(t("cancel")) } },
        confirmButton = {
            if (voice && ready == null) {
                TextButton(enabled = elapsed >= 1, onClick = { stop() }) { Text(stringResource(R.string.next_stop_recording)) }
            } else {
                Button(enabled = ready != null, onClick = {
                    val file = pending
                    val info = ready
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
        })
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
    var playing by remember(path) { mutableStateOf(false) }
    fun release() {
        player?.release()
        player = null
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
            position = player?.currentPosition ?: 0
            delay(200)
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TextButton(colors = attachmentButtonColors(onAccent), enabled = path != null && (player == null || duration > 0),onClick = {
            try {
                val audio = player
                if (audio == null) {
                    val next = MediaPlayer()
                    player = next
                    duration = 0
                    next.setOnPreparedListener {
                        if (player === it) {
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
                    if (playing) audio.pause() else audio.start()
                    playing = !playing
                }
            } catch (_: Exception) { release(); host.showNotice(host.text("attachmentFailed")) }
        }) { Text(stringResource(if (playing) R.string.next_pause_audio else R.string.next_play_audio)) }
        val wave = if (onAccent) LocalContentColor.current else MaterialTheme.colorScheme.primary
        LinearWavyProgressIndicator(progress = { position.toFloat()/duration.coerceAtLeast(1) },
            color = wave, trackColor = wave.copy(alpha = .25f), modifier = Modifier.weight(1f))
        Text(clockText((if (playing) position else duration)/1000),Modifier.padding(start = 8.dp))
    }
}
