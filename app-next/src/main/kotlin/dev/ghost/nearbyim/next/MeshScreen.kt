package dev.ghost.nearbyim.next

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ghost.nearbyim.R
import dev.ghost.nearbyim.ChatStore
import dev.ghost.nearbyim.mesh.MeshDiagnostics
import dev.ghost.nearbyim.mesh.MeshClient
import dev.ghost.nearbyim.mesh.MeshCapabilities
import dev.ghost.nearbyim.mesh.MeshReception
import dev.ghost.nearbyim.mesh.MeshText

private fun radioPermissions(mode: String): List<String> = when {
    mode == "ble" && Build.VERSION.SDK_INT >= 31 -> listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE)
    mode == "ble" -> listOf(Manifest.permission.ACCESS_FINE_LOCATION)
    Build.VERSION.SDK_INT >= 33 -> listOf(Manifest.permission.NEARBY_WIFI_DEVICES)
    else -> listOf(Manifest.permission.ACCESS_FINE_LOCATION)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MeshNearbyScreen(privateState: NextState, composer: MeshComposer, onPrivate: () -> Unit,
                              onDockOpen: (Boolean) -> Unit, onForward: (ChatStore.Conversation, String) -> Unit) {
    val context = LocalContext.current
    val state by MeshClient.state.collectAsStateWithLifecycle()
    val nickname = privateState.nickname
    val capabilities = remember(context) { MeshCapabilities.read(context) }
    val mode = MeshReception.mode(context, capabilities) ?: "ble"
    var options by rememberSaveable { mutableStateOf(false) }
    var forwarding by remember { mutableStateOf<String?>(null) }
    var historyRules by rememberSaveable { mutableStateOf(false) }
    var receptionNotice by rememberSaveable { mutableStateOf(false) }
    var requestedAfterNotice by rememberSaveable { mutableStateOf<String?>(null) }
    var diagnosticReport by remember { mutableStateOf("") }
    var diagnostics by remember { mutableStateOf(false) }
    var permissionError by remember { mutableStateOf(false) }
    var bluetoothError by remember { mutableStateOf(false) }
    var pendingStart by rememberSaveable { mutableStateOf<String?>(null) }
    val exportScope = rememberCoroutineScope()
    var pendingExport by rememberSaveable { mutableStateOf<String?>(null) }
    var exporting by remember { mutableStateOf(false) }
    val saveDiagnostics = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val report = pendingExport
        pendingExport = null
        if (uri != null && report != null) {
            exportScope.launch {
                val saved = withContext(Dispatchers.IO) {
                    try {
                        val output = context.contentResolver.openOutputStream(uri, "wt")
                            ?: throw java.io.IOException("document_unavailable")
                        output.bufferedWriter(Charsets.UTF_8).use { it.write(report) }
                        true
                    } catch (_: java.io.IOException) { false }
                    catch (_: SecurityException) { false }
                }
                exporting = false
                Toast.makeText(context, if (saved) R.string.mesh_export_saved else R.string.mesh_export_failed, Toast.LENGTH_LONG).show()
            }
        } else exporting = false
    }
    fun begin() {
        val request = pendingStart ?: return
        pendingStart = null
        MeshClient.selectMode(context, request)
    }
    val discoverable = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { }
    val enableBluetooth = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) begin()
        else { pendingStart = null; bluetoothError = true }
    }
    fun afterPermissions() {
        val request = pendingStart ?: return
        if (request == "ble") {
            try {
                val manager = context.getSystemService(android.bluetooth.BluetoothManager::class.java)
                if (manager?.adapter?.isEnabled == false) { enableBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)); return }
            } catch (_: SecurityException) { permissionError = true; pendingStart = null; return }
        }
        begin()
    }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val request = pendingStart
        if (request != null && radioPermissions(request).all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) afterPermissions()
        else { permissionError = true; pendingStart = null }
    }
    val busy = state.running || state.starting
    LaunchedEffect(state.running) {
        if (state.running && !MeshReception.noticeSeen(context)) receptionNotice = true
    }
    fun requestAccess(request: String) {
        permissionError = false
        bluetoothError = false
        pendingStart = request
        val missing = radioPermissions(request).filter { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }.toMutableList()
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            missing.add(Manifest.permission.POST_NOTIFICATIONS)
        if (missing.isEmpty()) afterPermissions() else permissions.launch(missing.toTypedArray())
    }
    fun chooseMode(request: String) {
        if (MeshReception.noticeSeen(context)) requestAccess(request)
        else {
            requestedAfterNotice = request
            receptionNotice = true
        }
    }
    val error = when {
        permissionError || state.error == "mesh_permission_required" -> R.string.mesh_permission
        bluetoothError -> R.string.mesh_enable_bt
        state.error == "mesh_location_required" -> R.string.mesh_location
        state.error == "mesh_unsupported_platform" -> R.string.mesh_platform_unsupported
        state.error.startsWith("mesh_unsupported") || state.error == "mesh_core_missing" -> R.string.mesh_unavailable
        state.error == "mesh_send_invalid" -> R.string.mesh_too_long
        state.error in listOf("mesh_send_rejected", "mesh_command_busy") -> R.string.mesh_send_busy
        state.error == "mesh_radio_failed" -> R.string.mesh_temporarily_unavailable
        state.error.isNotEmpty() -> R.string.mesh_error_generic
        !busy && capabilities.modes.isEmpty() -> if (capabilities.platformSupported) R.string.mesh_unavailable else R.string.mesh_platform_unsupported
        else -> null
    }
    val bodyLimit = MeshText.bodyLimit(nickname)
    val statusIssue = when (error) {
        null -> null
        R.string.mesh_too_long -> stringResource(error, bodyLimit)
        else -> stringResource(error)
    }
    val visible = state.copy(messages = state.messages.filterNot { it.id in composer.deleted })
    MeshChatContent(visible, composer.text, composer.pending != null,
        onDraft = { composer.text = it },
        onSend = {
            if (composer.pending == null) {
                val body = composer.text
                val quote = composer.reply
                MeshClient.send(context, quotedText(quote, body), nickname)?.let {
                    composer.pending = MeshSubmission(it, body, quote)
                }
            }
        },
        onOptions = { options = true }, onPrivate = onPrivate,
        statusIssue = statusIssue,
        statusAction = {
            when {
                permissionError -> TextButton(onClick = {
                    context.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:" + context.packageName)))
                }) { Text(stringResource(R.string.mesh_open_settings)) }
                state.error == "mesh_location_required" -> TextButton(onClick = {
                    context.startActivity(Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                }) { Text(stringResource(R.string.mesh_location_settings)) }
                !busy && capabilities.supports(mode) && pendingStart == null &&
                    (bluetoothError || state.error == "mesh_permission_required" ||
                        state.error == "mesh_radio_failed" && mode == "ble") ->
                    TextButton(onClick = { chooseMode(mode) }) { Text(stringResource(R.string.mesh_radio_access)) }
            }
        },
        bodyLimit = bodyLimit, privateState = privateState, onDockOpen = onDockOpen, reply = composer.reply,
        onCancelReply = { composer.reply = null },
        messageOptions = { message ->
            val quote = quotePreview(message.body)
            TextMessageOptions(
                reply = if (quote.isNotBlank()) ({ composer.reply = "$quote 〔↩1m:${message.id}〕" }) else null,
                forward = { forwarding = message.body },
                delete = { composer.deleted.add(message.id) },
                emojiReply = if (quote.isNotBlank() && state.running && composer.pending == null) ({ emoji ->
                    if (MeshClient.send(context, meshReactionText(message.id, message.body, emoji), nickname) == null)
                        Toast.makeText(context, R.string.mesh_send_busy, Toast.LENGTH_SHORT).show()
                }) else null,
            )
        })
    forwarding?.let { text ->
        ForwardTextDialog(privateState.conversations, onDismiss = { forwarding = null }, preview = text) {
            forwarding = null
            onForward(it, text)
        }
    }
    if (historyRules) AlertDialog(onDismissRequest = { historyRules = false },
        title = { Text(stringResource(R.string.mesh_history_short)) },
        text = { Text(stringResource(R.string.mesh_history_rule), Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(onClick = { historyRules = false }) { Text(stringResource(R.string.mesh_close)) } })
    if (receptionNotice) {
        fun dismissNotice() {
            receptionNotice = false
            requestedAfterNotice = null
            MeshReception.markNoticeSeen(context)
        }
        MeshReceptionNotice(onDismiss = ::dismissNotice, onConfirm = {
            val request = requestedAfterNotice
            dismissNotice()
            if (request != null) requestAccess(request)
        })
    }
    if (options) ModalBottomSheet(onDismissRequest = { options = false }) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.mesh_options), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.mesh_transport), style = MaterialTheme.typography.titleMedium)
            if (!capabilities.platformSupported) Text(stringResource(R.string.mesh_platform_unsupported))
            listOf("ble" to R.string.mesh_ble, "aware" to R.string.mesh_aware).forEach { (value, label) ->
                if (capabilities.supports(value)) FilterChip(
                    selected = (if (busy) state.mode else mode) == value,
                    enabled = !state.starting && pendingStart == null,
                    onClick = {
                        if (value != state.mode || !state.running) {
                            options = false
                            chooseMode(value)
                        }
                    },
                    label = { Text(stringResource(label)) })
                else if (capabilities.platformSupported) Text(stringResource(R.string.mesh_mode_unsupported, stringResource(label)),
                    style = MaterialTheme.typography.bodySmall)
            }
            Text(stringResource(if ((if (busy) state.mode else mode) == "ble") R.string.mesh_ble_hint else R.string.mesh_aware_hint),
                style = MaterialTheme.typography.bodySmall)
            if (state.running && state.mode == "ble") TextButton(onClick = {
                try { discoverable.launch(Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
                    .putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 300)) }
                catch (_: RuntimeException) { bluetoothError = true }
            }) { Text(stringResource(R.string.mesh_visible)) }
            HorizontalDivider()
            Text(stringResource(R.string.mesh_neighbors, state.neighbors.size), style = MaterialTheme.typography.bodySmall)
            if (state.running && state.relay) Text(stringResource(R.string.mesh_relay_on),
                style = MaterialTheme.typography.bodySmall)
            Text(stringResource(R.string.mesh_public_notice), style = MaterialTheme.typography.bodySmall)
            Text(stringResource(R.string.mesh_receive_rule), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { options = false; historyRules = true }) {
                Text(stringResource(R.string.mesh_history_short))
            }
            TextButton(onClick = { options = false; diagnosticReport = MeshDiagnostics.report(context, state); diagnostics = true }) {
                Text(stringResource(R.string.mesh_details))
            }
        }
    }
    if (diagnostics) DetailSheet(stringResource(R.string.mesh_details),{diagnostics=false}) {
        val snapshot = remember(diagnosticReport) { runCatching { org.json.JSONObject(diagnosticReport).optJSONObject("mesh") }.getOrNull() }
        val radio = snapshot?.optString("mode") ?: state.mode
        Fact(stringResource(R.string.mesh_transport),when(radio) {
            "ble" -> stringResource(R.string.mesh_ble)
            "aware" -> stringResource(R.string.mesh_aware)
            else -> t("disconnected")
        })
        Fact(t("connectionStatus"),when {
            snapshot?.optBoolean("starting") == true -> stringResource(R.string.mesh_starting)
            snapshot?.optBoolean("running") == true -> stringResource(R.string.mesh_neighbors,snapshot.optInt("direct_neighbors"))
            else -> t("disconnected")
        })
        if (snapshot?.optBoolean("relay") == true) Text(stringResource(R.string.mesh_relay_on))
        if (statusIssue != null) Text(statusIssue,color=MaterialTheme.colorScheme.error)
        Text(stringResource(R.string.mesh_diagnostics_hint),style = MaterialTheme.typography.bodyMedium)
        Button(onClick = {
            pendingExport = diagnosticReport
            exporting = true
            saveDiagnostics.launch("nearby-mesh-${System.currentTimeMillis()}.txt")
        }, enabled = !exporting && pendingExport == null) { Text(stringResource(R.string.mesh_export_diagnostics)) }
        Disclosure(stringResource(R.string.detail_raw_report)) {
            SelectionContainer { Text(diagnosticReport,style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
internal fun MeshReceptionNotice(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.mesh_confirm_title)) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(stringResource(R.string.mesh_public_notice))
                Text(stringResource(R.string.mesh_receive_rule))
                Text(stringResource(R.string.mesh_history_rule))
            }
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.mesh_confirm)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.mesh_cancel)) } })
}
