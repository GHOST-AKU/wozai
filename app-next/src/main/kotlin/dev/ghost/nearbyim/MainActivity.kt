package dev.ghost.nearbyim

import android.Manifest
import android.app.KeyguardManager
import android.bluetooth.BluetoothAdapter
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Bitmap
import android.net.Uri
import android.os.*
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.ghost.nearbyim.core.*
import dev.ghost.nearbyim.next.*
import dev.ghost.nearbyim.mesh.MeshAndroidPlatform
import dev.ghost.nearbyim.mesh.MeshClient
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import dev.ghost.nearbyim.transport.Peer
import java.io.Serializable
import java.util.concurrent.Executors
import kotlin.random.Random
import dev.ghost.nearbyim.verification.QrCodes

/** Compose is an observer of the existing service; it never owns a wire session. */
class MainActivity : ComponentActivity() {
    var state by mutableStateOf(NextState())
        private set
    internal var vividAccent by mutableStateOf(false)
        private set
    internal var dynamicColors by mutableStateOf(false)
    internal var accent by mutableStateOf(NextAccent.PURPLE)
        private set
    private var controller by mutableStateOf<ChatController?>(null)
    internal val chatController: ChatController? get() = controller?.focused()
    private var bound = false
    private var resumed = false
    internal var searchTarget by mutableStateOf<Pair<String,String>?>(null)
    internal var notificationDestination by mutableStateOf<String?>(null)
        private set
    private var viewingDestination: String? = null
    private val notificationOwner = System.identityHashCode(this)
    private val autoLink = PrivateAutoLink()
    private var observedPrivatePeer: String? = null
    private var observedPrivateStatus = ""
    private var queuedText: ConnectAndSend? = null
    private val privateWork = Runnable { advancePrivateConnection() }
    private var restoredPeer: String? = null
    private var restoredName: String? = null
    private var draftPeer: String? = null
    private var draft = ""
    internal var shared by mutableStateOf<IncomingShare?>(null)
        private set
    private var forwardedText: Pair<String, String>? = null
    private var draftLoading = false
    private var draftGeneration = 0
    private var notice = ""
    private var handledSave: String? = null
    private var revision = 0L
    private var pending: Action? = null
    private var pendingStage: String? = null
    private var pickerSearchMode: Int? = null
    private var selection: AttachmentSelectionSession? = null
    private var selectionUris: ArrayList<Uri>? = null
    private var selectionConfirmed = false
    private val attachmentThumbnails = lazy { SelectionThumbnails(applicationContext, 512) }
    private var retryRecordId: String? = null
    private var routePermissionPending = false
    private var pickAfterRoute: Boolean? = null
    private var galleryPeer: String? = null
    private var galleryRecord: AttachmentRecord? = null
    // A document picked while browsing a saved location must never be queued for sending.
    private val browseSaved = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {}
    internal fun browseSavedLocation(intent: Intent) = browseSaved.launch(intent)

    private val galleryPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) resumeGallerySave()
        else {
            galleryPeer = null
            galleryRecord = null
            showNotice(text("gallerySavePermission"))
        }
    }
    private var exportPeer: String? = null
    private var exportRecord: AttachmentRecord? = null
    private var exportUri: Uri? = null
    private var exportFlags = 0
    private var visiblePeer: String? = null
    private var visibleIds = emptyList<String>()
    private val visibility = ReadVisibility()
    private val main = Handler(Looper.getMainLooper())
    // Coalesce service notifications only. Draft edits and action callbacks stay immediate.
    private var observerScheduled = false
    private var lastObservedAt = 0L
    private val observedRefresh = Runnable {
        observerScheduled = false
        lastObservedAt = SystemClock.uptimeMillis()
        if (bound) refresh()
    }
    private val observer = Runnable {
        val c = controller
        val saved = c?.savedMessageId != null && c.savedMessageId != handledSave &&
            shouldHandleSave(draftPeer, c.savedMessagePeer, draftLoading)
        if (c != null && (c.approvalId != state.approvalId || c.openedPrivateChat != state.openedPrivateChat ||
                observerNeedsImmediateRefresh(state, c.selectedId, c.connectedPeerId,
                    c.connected, c.connecting, c.savingMessage, saved))) {
            main.removeCallbacks(observedRefresh); observerScheduled = false
            lastObservedAt = SystemClock.uptimeMillis()
            refresh()
        } else if (!observerScheduled) {
            observerScheduled = true
            main.postDelayed(observedRefresh, (250L - (SystemClock.uptimeMillis() - lastObservedAt)).coerceAtLeast(0L))
        }
    }
    private val identityWorker = Executors.newSingleThreadExecutor()
    private var identityRequest: IdentityVerification? = null
    private var identityResult: String? = null
    private var identityImage: Uri? = null
    private var identityExport: Uri? = null
    private var identityWorking = false
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            val service = (binder as ChatService.LocalBinder).service()
            service.useNextReception()
            service.onIncomingMessages { message ->
                val author = message.name().ifBlank { AndroidText.get(service, "unnamedDevice") }
                val preview = if (message.attachment()) service.getString(R.string.next_notification_file, message.body()) else message.body()
                MessageNotifications.post(service, message.peer(), author, preview, message.id(),
                    generation = message.generation(), avatarRoot = service.controller.avatarRoot(message.peer()))
            }
            controller = service.controller
            controller?.useScopedAttachmentProgress()
            controller?.enableMessageEvents()
            val peer = restoredPeer
            if (controller?.selectedId == null && peer != null)
                controller?.selectConversation(ChatStore.Conversation(peer, restoredName ?: "", 0))
            controller?.observe(observer)
            resumeAttachmentPicker()
            resumeAttachmentResult()
            resumeGallerySave()
            resumeExport()
            resumeIdentityResult()
            if (pendingStage == "bluetoothResult") finishBluetoothEnable()
            else if (pendingStage == null || pendingStage == "ready") pending?.let { prepare(it) }
            restorePrivateReception()
        }
        override fun onServiceDisconnected(name: ComponentName) {
            controller = null
            queuedText = null
            visibility.clear()
            main.removeCallbacks(privateWork)
            main.removeCallbacks(observedRefresh); observerScheduled = false
            refresh()
        }
    }

    private data class Action(val kind: String, val mode: Int = Peer.LAN, val peer: Peer? = null,
                              val address: String? = null, val id: String? = null,
                              val remember: Boolean = true) : Serializable

    private val permissionResult = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val action = pending ?: return@registerForActivityResult
        pendingStage = null
        if (required(action).all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) prepare(action)
        else { pending = null; showNotice(text("bluetoothPermissionBody")) }
    }
    private val bluetoothResult = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        pendingStage = "bluetoothResult"
        finishBluetoothEnable()
    }
    private val discoverableResult = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode <= 0) showNotice(text("bluetoothEnableCanceled"))
    }
    private val attachmentPicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val selectedCount = result.data?.clipData?.itemCount ?: 0
        if (result.resultCode == RESULT_OK && selectedCount > AttachmentBatchQueue.MAX_PENDING) {
            clearAttachmentSelection()
            showNotice(text("attachmentBatchLimit", AttachmentBatchQueue.MAX_PENDING))
            return@registerForActivityResult
        }
        val uris = try {
            if (result.resultCode == RESULT_OK) AttachmentSelection.from(result.data) else emptyList()
        } catch (_: IllegalArgumentException) {
            clearAttachmentSelection()
            showNotice(text("attachmentFailed"))
            return@registerForActivityResult
        }
        if (uris.isEmpty()) { clearAttachmentSelection(); return@registerForActivityResult }
        uris.forEach { uri ->
            try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            catch (_: SecurityException) { /* Some providers offer a temporary grant only. */ }
        }
        selectionUris = ArrayList(uris)
        selectionConfirmed = false
        resumeAttachmentResult()
    }
    private val routePermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        routePermissionPending = false
        resumeAttachmentPicker()
    }
    private val retryDocument = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) clearAttachmentSelection()
        else {
            try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            catch (_: SecurityException) { /* The engine can use a temporary read grant. */ }
            selectionUris = arrayListOf(uri)
            selectionConfirmed = false
            resumeAttachmentResult()
        }
    }
    private val attachmentPreview = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK && selection != null) {
            try { selectionUris = ArrayList(AttachmentSelection.from(result.data)); selectionConfirmed = true; resumeAttachmentResult() }
            catch (_: IllegalArgumentException) { clearAttachmentSelection(); showNotice(text("attachmentFailed")) }
        } else clearAttachmentSelection()
    }
    private val export = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val peer = exportPeer
        val record = exportRecord
        val uri = result.data?.data
        if (result.resultCode == RESULT_OK && peer != null && record != null && uri != null) {
            exportUri = uri; exportFlags = result.data?.flags ?: 0
            resumeExport()
        } else clearAttachmentExport()
    }
    private val folder = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        if (result.resultCode == RESULT_OK && uri != null) {
            try {
                AttachmentLocations.get(this).selectDirectory(uri, result.data?.flags ?: 0).whenComplete { _, error ->
                    runOnUiThread { if (error != null) showNotice(text("receiveFolderUnavailable")) else refresh() }
                }
            } catch (_: Exception) { showNotice(text("receiveFolderUnavailable")) }
        }
    }

    private val identityScan = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            identityResult = result.data?.getStringExtra("code")
            identityImage = result.data?.data?.takeIf { it.scheme == "content" }
            if (identityResult == null && identityImage == null) { clearIdentityRequest(); showNotice(text("verificationReadFailed")) }
            else resumeIdentityResult()
        } else clearIdentityRequest()
    }
    private val identityPhoto = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) clearIdentityRequest()
        else { identityImage = uri; resumeIdentityResult() }
    }
    private val identitySave = registerForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        if (uri == null) clearIdentityRequest()
        else { identityExport = uri; resumeIdentityResult() }
    }

    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppAppearance.wrap(AppLanguage.wrap(base)))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        notificationDestination = savedInstanceState?.getString("notificationDestination")
            ?: if (savedInstanceState == null) MessageNotifications.destination(intent) else null
        if (savedInstanceState == null) receiveShare(intent)
        else if (savedInstanceState.containsKey("shareText")) {
            @Suppress("DEPRECATION")
            val files = savedInstanceState.getParcelableArrayList<Uri>("shareFiles").orEmpty()
            shared = IncomingShare(savedInstanceState.getString("shareText").orEmpty(), files,
                savedInstanceState.getString("shareRecipient"))
        }
        MessageNotifications.registerChannels(this)
        // The Compose navigation surface extends into the system navigation inset.
        enableEdgeToEdge(navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT))
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        restoredPeer = savedInstanceState?.getString("peer")
        restoredName = savedInstanceState?.getString("peerName")
        handledSave = savedInstanceState?.getString("handledSave")
        @Suppress("DEPRECATION")
        pending = savedInstanceState?.getSerializable("pending") as? Action
        pendingStage = savedInstanceState?.getString("pendingStage")
        savedInstanceState?.getString("selectionPeer")?.let {
            selection = AttachmentSelectionSession(it, savedInstanceState.getLong("selectionToken"),
                savedInstanceState.getString("selectionIdentity") ?: "")
        }
        @Suppress("DEPRECATION")
        val savedUris = savedInstanceState?.getParcelableArrayList<Uri>("selectionUris")
        selectionUris = savedUris
        if (savedInstanceState?.containsKey("pickAfterRoute") == true) {
            pickAfterRoute = savedInstanceState.getBoolean("pickAfterRoute")
            routePermissionPending = savedInstanceState.getBoolean("routePermissionPending")
        }
        selectionConfirmed = savedInstanceState?.getBoolean("selectionConfirmed") ?: false
        retryRecordId = savedInstanceState?.getString("retryRecordId")
        galleryPeer = savedInstanceState?.getString("galleryPeer")
        galleryRecord = savedInstanceState?.getString("galleryRecord")?.let {
            runCatching { AttachmentRecord.decode(it) }.getOrNull()
        }
        exportPeer = savedInstanceState?.getString("exportPeer")
        exportUri = savedInstanceState?.getString("exportUri")?.let(Uri::parse)
        exportFlags = savedInstanceState?.getInt("exportFlags") ?: 0
        savedInstanceState?.getString("exportRecord")?.let {
            try { exportRecord = AttachmentRecord.decode(it) } catch (_: Exception) { exportPeer = null }
        }
        savedInstanceState?.getString("identityPeer")?.let { peer ->
            try { identityRequest = IdentityVerification(peer, savedInstanceState.getString("identityLocal")!!,
                savedInstanceState.getString("identityRemote")!!, savedInstanceState.getString("identityGeneration")!!, false) }
            catch (_: Exception) { identityRequest = null }
        }
        identityResult = savedInstanceState?.getString("identityResult")
        identityImage = savedInstanceState?.getString("identityImage")?.let(Uri::parse)
        identityExport = savedInstanceState?.getString("identityExport")?.let(Uri::parse)
        accent = NextAccent.read(this)
        vividAccent = NextAccent.vividEnabled(this)
        dynamicColors = NextAccent.dynamic(this)
        setContent { NextTheme(accent, dynamicColors, vividAccent) { NextApp(state, this) } }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                val radios = MeshAndroidPlatform.radioChanges(this@MainActivity).shareIn(this, SharingStarted.Eagerly, replay = 1)
                launch {
                    radios.collect {
                        autoLink.resume(SystemClock.uptimeMillis())
                        restorePrivateReception()
                        refresh()
                    }
                }
                MeshClient.restoreReception(this@MainActivity, radios)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        bound = bindService(Intent(this, ChatService::class.java), connection, BIND_AUTO_CREATE)
    }
    override fun onResume() {
        super.onResume()
        resumed = true
        syncNotificationVisibility()
        autoLink.resume(SystemClock.uptimeMillis())
        restorePrivateReception()
        refresh()
        main.post(readTick)
    }
    override fun onPause() {
        resumed = false
        syncNotificationVisibility()
        visibility.clear()
        main.removeCallbacks(readTick)
        main.removeCallbacks(privateWork)
        super.onPause()
    }
    override fun onStop() {
        restoredPeer = state.selectedId; restoredName = state.selectedName
        queuedText = null
        controller?.unobserve(observer)
        main.removeCallbacks(observedRefresh); observerScheduled = false
        if (bound) unbindService(connection)
        bound = false; controller = null
        super.onStop()
    }
    override fun onDestroy() {
        if (attachmentThumbnails.isInitialized()) attachmentThumbnails.value.close()
        identityWorker.shutdownNow()
        draftGeneration++
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("notificationDestination", notificationDestination)
        outState.putString("peer", state.selectedId)
        outState.putString("peerName", state.selectedName)
        outState.putString("handledSave", handledSave)
        outState.putSerializable("pending", pending)
        outState.putString("pendingStage", pendingStage)
        selection?.let {
            outState.putString("selectionPeer", it.peer); outState.putLong("selectionToken", it.token)
            outState.putString("selectionIdentity", it.identity)
        }
        pickAfterRoute?.let {
            outState.putBoolean("pickAfterRoute", it)
            outState.putBoolean("routePermissionPending", routePermissionPending)
        }
        outState.putParcelableArrayList("selectionUris", selectionUris)
        outState.putBoolean("selectionConfirmed", selectionConfirmed)
        outState.putString("retryRecordId", retryRecordId)
        outState.putString("galleryPeer", galleryPeer)
        outState.putString("galleryRecord", galleryRecord?.encode())
        outState.putString("exportPeer", exportPeer)
        outState.putString("exportRecord", exportRecord?.encode())
        outState.putString("exportUri", exportUri?.toString())
        outState.putInt("exportFlags", exportFlags)
        identityRequest?.let {
            outState.putString("identityPeer", it.peerId); outState.putString("identityLocal", it.localRoot)
            outState.putString("identityRemote", it.remoteRoot); outState.putString("identityGeneration", it.generation)
        }
        outState.putString("identityResult", identityResult)
        outState.putString("identityImage", identityImage?.toString())
        outState.putString("identityExport", identityExport?.toString())
        shared?.let {
            outState.putString("shareText", it.text)
            outState.putParcelableArrayList("shareFiles", ArrayList(it.files))
            outState.putString("shareRecipient", it.recipient)
        }
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        receiveShare(intent)
        notificationDestination = MessageNotifications.destination(intent)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        syncNotificationVisibility()
    }

    internal fun showNotificationDestination(destination: String?) {
        viewingDestination = destination
        syncNotificationVisibility()
    }

    private fun syncNotificationVisibility() {
        MessageNotifications.visible(this, notificationOwner, viewingDestination.takeIf { resumed && hasWindowFocus() })
    }

    internal fun consumeNotificationDestination() { notificationDestination = null }

    internal fun openNotificationSettings(channel: String) {
        try { startActivity(MessageNotifications.settings(this, channel)) }
        catch (_: ActivityNotFoundException) { openAppSettings() }
    }

    private fun refresh() {
        val c = controller
        if (c == null) {
            state = state.withoutService()
            return
        }
        if (draftPeer != c.selectedId) loadDraft(c.selectedId)
        if (c.savedMessageId != null && c.savedMessageId != handledSave && shouldHandleSave(draftPeer, c.savedMessagePeer, draftLoading)) {
            handledSave = c.savedMessageId
            AndroidDrafts.get(this).clearIfUnchanged(c.savedMessagePeer, c.savedMessageBody) { error ->
                if (error != null) showNotice(text("draftSaveFailed"))
            }
            draft = draftAfterSave(draftPeer, draft, c.savedMessagePeer, c.savedMessageBody)
        }
        val folder = try { AttachmentLocations.get(this).directory() } catch (_: Exception) { null }
        val folderConfigured = folder != null
        val folderName = folder?.name() ?: text("receiveFolderPrivate")
        val selected = c.selectedId
        val lane = c.focused()
        val approval = c.approvalSession()
        val connectingHere = selected != null && lane.connecting && lane.connectionPeer() == selected
        val reconnectPossible = selected != null && c.rememberedRoot(selected) != null && automaticModes(c, selected).isNotEmpty()
        state = NextState(
            ready = true, nickname = c.nickname,
            conversations = c.conversations.toList(), trusted = c.trustedDevices.toList(), peers = c.peers.values.toList(),
            hasOlder = c.hasOlderMessages, loadingHistory = c.loadingHistory,
            messages = c.messages.toList(), selectedId = c.selectedId, selectedName = c.selectedName ?: "",
            connectedPeers = c.connectedPeers(), canMutate = lane.canMutate(), canReact = lane.canReact(),
            connectedId = lane.connectedPeerId, connected = lane.connected, connecting = lane.connecting,
            connectedMode = lane.sessionMode.takeIf { lane.connected && lane.connectedPeerId != null },
            status = AndroidText.get(this, lane.status), error = AndroidText.get(this, lane.error),
            lanRunning = c.lanRunning, bluetoothRunning = c.bluetoothRunning,
            lanSearching = c.lanSearching, bluetoothSearching = c.bluetoothSearching,
            lanInfo = AndroidText.get(this, c.lanInfo), bluetoothInfo = AndroidText.get(this, c.bluetoothInfo),
            bluetoothAvailable = c.bluetoothAvailable(), approvalId = approval.approvalId, approvalName = approval.approvalName ?: "",
            canSend = lane.canSend(), canAttach = lane.canSendAttachment(), saving = lane.savingMessage,
            textLimit = if (lane.connectedPeerId == selected) lane.textLimit() else TextLimits.LEGACY_BYTES,
            openedPrivateChat = c.openedPrivateChat, connectingSelected = connectingHere,
            lanListening = c.lanListening, bluetoothListening = c.bluetoothListening,
            canConnectOnSend = selected != null && selected == autoLink.peer && !lane.savingMessage &&
                (c.rememberedRoot(selected) != null || connectingHere && lane.privateProof(selected) != null),
            sendingAfterConnect = queuedText?.peer != null && queuedText?.peer == selected,
            waitingForIdleSession = reconnectPossible && !connectingHere && selected !in c.connectedPeers() && !c.canAddSession(),
            canSwitchPrivateSession = c.canAddSession(),
            privateRetryPaused = autoLink.paused || autoLink.exhausted,
            draft = draft, draftLoading = draftLoading, notice = notice, readReceipts = c.readReceiptsEnabled(),
            encrypted = lane.endToEndEncrypted(selected), verification = lane.verification(selected),
            identityBusy = identityRequest != null || identityWorking,
            folderConfigured = folderConfigured, receiveFolder = folderName, revision = ++revision,
        )
        schedulePrivateWork(c)
    }

    private fun loadDraft(peer: String?) {
        draftPeer = peer; draft = ""; draftLoading = peer != null
        val generation = ++draftGeneration
        if (peer == null) return
        AndroidDrafts.get(this).load(peer) { value, error ->
            if (generation == draftGeneration && draftPeer == peer && !isDestroyed) {
                draft = value; draftLoading = error != null
                if (error != null) notice = text("draftLoadRetry")
                refresh()
                applyForwardedDraft()
            }
        }
    }
    fun editDraft(value: String) {
        val peer = draftPeer ?: return
        if (!draftSelectionCurrent(state.selectedId, draftPeer, controller?.selectedId, draftLoading)) return
        if (TextLimits.draftBytes(value) > TextLimits.DRAFT_BYTES) {
            showNotice(text("draftEditTooLarge", TextLimits.DRAFT_BYTES)); return
        }
        val canceledDeferredSend = queuedText != null && queuedText?.body != value
        if (canceledDeferredSend) queuedText = null
        draft = value
        AndroidDrafts.get(this).save(peer, value) { error -> if (error != null) showNotice(text("draftSaveFailed")) }
        state = state.copy(draft = value, sendingAfterConnect = queuedText != null)
        if (canceledDeferredSend) controller?.let(::schedulePrivateWork)
    }
    fun retryDraft() { loadDraft(draftPeer); refresh() }
    fun sendText(quote: String? = null, reference: String? = null): Boolean {
        val c = chatController ?: return false
        val peer = c.selectedId ?: return false
        if (!draftSelectionCurrent(state.selectedId, draftPeer, peer, draftLoading) || queuedText != null) return false
        val body = quotedText(quote, draft)
        if (draft.isBlank()) return false
        if (canSubmitText(body, c.textLimit(), c.canSend(), draftLoading)) return c.sendReply(body, draft, reference)
        if (!resumed || autoLink.peer != peer || !state.canConnectOnSend ||
            !TextLimits.canSend(body, TextLimits.LEGACY_BYTES)) return false
        val savedRoot = c.rememberedRoot(peer)
        if (savedRoot != null) {
            autoLink.requestNow(SystemClock.uptimeMillis())
            return c.queueOffline(peer, body, draft, reference)
        }
        val proof = c.privateProof(peer)
        val root = proof?.root() ?: return false
        val now = SystemClock.uptimeMillis()
        queuedText = ConnectAndSend(peer, root, proof.generation(), draft, now + 60_000, body, reference)
        if (!c.connecting) autoLink.requestNow(now)
        refresh()
        return true
    }

    internal fun sendEmojiReply(peer: String, message: ChatStore.Message, emoji: String) {
        if (chatController?.react(peer, message.id, message.outgoing, emoji) != true) showNotice(text("notConnected"))
    }

    internal fun deleteText(peer: String, message: ChatStore.Message) {
        controller?.deleteText(peer, message.id, message.outgoing)
    }

    internal fun forwardText(conversation: ChatStore.Conversation, body: String) {
        if (controller == null) { showNotice(text("notConnected")); return }
        forwardedText = conversation.id to body
        select(conversation)
        applyForwardedDraft()
    }

    private fun applyForwardedDraft() {
        val (peer, body) = forwardedText ?: return
        if (!draftSelectionCurrent(state.selectedId, draftPeer, controller?.selectedId, draftLoading) || peer != draftPeer) return
        forwardedText = null
        editDraft(if (draft.isEmpty()) body else "$draft\n\n$body")
    }

    internal fun showPrivateConversation(peer: String?) {
        val old = autoLink.peer
        if (old == peer) return
        autoLink.select(peer, controller?.localId.orEmpty(), SystemClock.uptimeMillis())
        observedPrivatePeer = null
        observedPrivateStatus = ""
        if (queuedText?.peer != peer) queuedText = null
        if (old != null) controller?.cancelAutomaticReconnect(old)
        refresh()
    }

    internal fun cancelDeferredSend() {
        queuedText = null
        refresh()
    }

    private fun automaticModes(c: ChatController, peer: String): List<Int> {
        val preferred = c.preferredMode(peer)
        val first = if (hasLiveLanEndpoint(c, peer)) Peer.LAN else preferred
        return listOf(first, if (first == Peer.LAN) Peer.BLUETOOTH else Peer.LAN).filter { mode ->
            c.listening(mode) &&
                (mode == Peer.LAN || c.trustedDevices.any { it.id == peer && it.bluetoothAddress != null })
        }
    }

    private fun hasLiveLanEndpoint(c: ChatController, peer: String): Boolean =
        c.searching(Peer.LAN) && c.peers.values.any { it.mode == Peer.LAN && it.peerId == peer }

    private fun stillPending(c: ChatController, request: ConnectAndSend, now: Long): Boolean =
        request.stillPending(autoLink.peer.takeIf { it == c.selectedId && it == draftPeer && !draftLoading },
            draft, c.rememberedRoot(request.peer), c.privateProof(request.peer)?.generation(), now)

    private fun schedulePrivateWork(c: ChatController) {
        main.removeCallbacks(privateWork)
        val peer = autoLink.peer ?: return
        if (!resumed || c.selectedId != peer) return
        val lane = c.focused()
        val now = SystemClock.uptimeMillis()
        val modes = automaticModes(c, peer)
        autoLink.observeRoutes(modes.toSet(), hasLiveLanEndpoint(c, peer), now)
        val here = lane.connectionPeer() == peer
        val ready = here && lane.connected
        autoLink.observeReady(ready, now)
        if (here && (lane.connecting || ready)) {
            observedPrivatePeer = peer
            observedPrivateStatus = lane.status.key
        } else if (observedPrivatePeer == peer && !lane.connecting) {
            // Older receivers can reject by closing while we wait for their approval.
            if (stopsAutomaticReconnect(lane.status.key, lane.error.key) ||
                (lane.status.key == "disconnected" && observedPrivateStatus == "waitingPeerConsent")) autoLink.pause()
            observedPrivatePeer = null
            observedPrivateStatus = ""
        }

        val request = queuedText
        var whenToRun = request?.let {
            if (!stillPending(lane, it, now) || autoLink.paused || lane.canSend()) now else it.expiresAt
        } ?: Long.MAX_VALUE
        if (!ready && !autoLink.paused && !autoLink.exhausted && pending == null &&
            modes.any { c.canReconnectAutomatically(peer, it) }) {
            whenToRun = minOf(whenToRun, maxOf(now, autoLink.nextAttempt))
        }
        if (whenToRun != Long.MAX_VALUE) main.postAtTime(privateWork, whenToRun)
    }

    private fun advancePrivateConnection() {
        val c = controller ?: return
        val peer = autoLink.peer ?: return
        if (!resumed || c.selectedId != peer) return
        val lane = c.focused()
        val now = SystemClock.uptimeMillis()
        val request = queuedText
        if (request != null) {
            if (!stillPending(lane, request, now) || autoLink.paused) {
                queuedText = null
                if (draft == request.body && draftPeer == request.peer)
                    showNotice(getString(R.string.next_private_draft_kept))
                refresh()
            } else if (lane.canSend()) {
                queuedText = null
                val proof = lane.privateProof(peer)
                if (request.matches(proof?.root(), proof?.generation()) && TextLimits.canSend(request.wireBody, lane.textLimit()))
                    lane.sendReply(request.wireBody, request.body, request.reference)
                else showNotice(getString(R.string.next_private_draft_kept))
                refresh()
                return
            }
        }
        if (!autoLink.paused && !autoLink.exhausted && pending == null && now >= autoLink.nextAttempt) {
            val candidates = automaticModes(c, peer).filter { c.canReconnectAutomatically(peer, it) }
            if (candidates.isNotEmpty()) {
                val mode = candidates[autoLink.attempts % candidates.size]
                autoLink.attempted(now, Random.nextLong(250, 1_001))
                c.reconnectAutomatically(peer, mode)
            }
        }
        refresh()
    }

    private fun restorePrivateReception() {
        val c = controller ?: return
        if (!resumed) return
        for (mode in listOf(Peer.LAN, Peer.BLUETOOTH)) {
            if (c.running(mode) || pending?.mode == mode) continue
            if (mode == Peer.BLUETOOTH && (!c.bluetoothAvailable() || !c.bluetoothEnabled() ||
                    required(Action("start", mode)).any { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED })) continue
            try { ensureListening(c, mode) }
            catch (_: RuntimeException) { showNotice(getString(R.string.next_private_restore_failed)) }
        }
    }

    private fun ensureListening(c: ChatController, mode: Int) {
        if (c.running(mode)) return
        startForegroundService(Intent(this, ChatService::class.java).setAction(ChatService.START))
        c.start(mode)
    }

    fun requestPrivateBluetoothAccess() = prepare(Action("receive", Peer.BLUETOOTH))
    fun search(mode: Int) { if (pickerSearchMode == mode) pickerSearchMode = null; prepare(Action("search", mode)) }
    fun stopSearch(mode: Int) { if (pickerSearchMode == mode) pickerSearchMode = null; controller?.stopSearch(mode) }
    internal fun discoverPrivateDevices(mode: Int): Boolean {
        val c = controller ?: return false
        if (!resumed || !c.listening(mode) || c.searching(mode) || c.connecting ||
            required(Action("search", mode)).any { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }) return false
        pickerSearchMode = mode
        c.search(mode)
        return true
    }
    internal fun stopPrivatePickerSearch(mode: Int) { if (pickerSearchMode == mode) stopSearch(mode) }
    fun discoverable() = prepare(Action("discoverable", Peer.BLUETOOTH))
    fun connect(peer: Peer, remember: Boolean) = prepare(Action("peer", peer.mode, peer = peer, remember = remember))
    fun connectAddress(address: String, remember: Boolean) = prepare(Action("address", address = address, remember = remember))
    fun reconnect(peer: String) {
        val c = controller ?: return
        if (autoLink.peer == peer && automaticModes(c, peer).isNotEmpty()) {
            autoLink.reset(SystemClock.uptimeMillis())
            refresh()
        } else prepare(Action("reconnect", c.preferredMode(peer), id = peer))
    }
    internal fun isCurrentPrivateDevice(peer: Peer): Boolean {
        val c = controller ?: return false
        val id = peer.peerId ?: c.trustedDevices.firstOrNull { peer.bluetoothAddress != null && it.bluetoothAddress == peer.bluetoothAddress }?.id
        return id != null && id in c.connectedPeers()
    }
    fun attachmentRoute(record: AttachmentRecord): String = chatController?.let { c ->
        if (c.selectedId != state.selectedId) return@let ""
        c.attachmentRoute(state.selectedId, record).key().takeIf { it.isNotEmpty() }?.let { text(it) }
    } ?: ""
    fun disconnect() {
        pending = null
        pendingStage = null
        queuedText = null
        autoLink.pause()
        chatController?.disconnectPrivately()
        refresh()
    }
    fun select(conversation: ChatStore.Conversation) {
        if (forwardedText?.first != conversation.id) forwardedText = null
        controller?.selectConversation(conversation)
        refresh()
    }
    fun approve(token: String, remember: Boolean) { controller?.acceptPrivateRequest(token, remember) }
    fun reject(token: String) { controller?.reject(token) }
    fun setNickname(value: String) {
        val c = controller ?: return
        c.setNickname(value)
        refresh()
    }
    fun setReadReceipts(value: Boolean) { controller?.setReadReceiptsEnabled(value) }
    fun revokeTrust(peer: String) { controller?.revokeTrust(peer) }

    private fun required(action: Action): List<String> = when {
        action.mode != Peer.BLUETOOTH -> emptyList()
        Build.VERSION.SDK_INT >= 31 -> buildList {
            add(Manifest.permission.BLUETOOTH_CONNECT)
            if (action.kind in listOf("search", "peer")) add(Manifest.permission.BLUETOOTH_SCAN)
            if (action.kind == "discoverable") add(Manifest.permission.BLUETOOTH_ADVERTISE)
        }
        action.kind == "search" -> listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        else -> emptyList()
    }

    private fun prepare(action: Action) {
        val c = controller
        if (c == null) { pending = action; pendingStage = "ready"; return }
        if (action.mode == Peer.BLUETOOTH && !c.bluetoothAvailable()) { pending = null; showNotice(text("unsupportedBluetooth")); return }
        pending = action
        val missing = required(action).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }.toMutableList()
        val prefs = getSharedPreferences("ui", MODE_PRIVATE)
        if (Build.VERSION.SDK_INT >= 33 && !prefs.getBoolean("notificationsAsked", false)) {
            prefs.edit().putBoolean("notificationsAsked", true).apply()
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                missing.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        try {
            when {
                missing.isNotEmpty() -> { pendingStage = "permissions"; permissionResult.launch(missing.toTypedArray()) }
                action.mode == Peer.BLUETOOTH && !c.bluetoothEnabled() -> {
                    pendingStage = "bluetooth"
                    bluetoothResult.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                }
                else -> execute(action)
            }
        } catch (_: RuntimeException) { pending = null; pendingStage = null; showNotice(text("bluetoothPermissionBody")) }
    }

    private fun finishBluetoothEnable() {
        val c = controller ?: return
        val action = pending ?: return
        pendingStage = null
        if (c.bluetoothEnabled()) execute(action)
        else { pending = null; showNotice(text("bluetoothEnableCanceled")) }
    }

    private fun execute(action: Action) {
        val c = controller ?: return
        pending = null; pendingStage = null
        try {
            if (action.kind in listOf("peer", "address", "reconnect") && c.hasSession()) {
                if (action.peer?.let(::isCurrentPrivateDevice) == true) {
                    c.requestPrivateChat(action.peer, action.remember)
                    return
                }
                if (!c.canAddSession()) {
                    showNotice(getString(R.string.next_private_request_busy))
                    return
                }
            }
            ensureListening(c, action.mode)
            when (action.kind) {
                "receive" -> refresh()
                "search" -> c.search(action.mode)
                "peer" -> action.peer?.let { c.requestPrivateChat(it, action.remember) }
                "address" -> c.requestPrivateAddress(action.address, action.remember)
                "reconnect" -> c.reconnect(action.id)
                "discoverable" -> discoverableResult.launch(Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
                    .putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 120))
            }
        } catch (_: RuntimeException) { showNotice(text("bluetoothFailed")) }
    }

    private fun receiveShare(intent: Intent) {
        try {
            val value = incomingShare(intent, packageName) ?: return
            shared = value
        } catch (_: RuntimeException) {
            shared = null
            showNotice(getString(R.string.next_share_invalid))
        }
    }

    internal fun cancelShare() { shared = null }

    internal fun chooseRecipient(conversation: ChatStore.Conversation) {
        val content = shared ?: return
        if (controller == null) return
        shared = if (content.files.isEmpty()) null else content.copy(text = "", recipient = conversation.id)
        if (content.text.isNotBlank()) forwardText(conversation, content.text)
        else select(conversation)
    }

    internal fun reviewShare(peer: String) {
        val content = shared ?: return
        val c = chatController ?: return
        if (content.recipient != peer || selection != null || !c.canSendAttachment()) return
        val identity = c.attachmentSelectionSession(peer) ?: return
        selection = AttachmentSelectionSession(peer, c.attachmentSessionToken(), identity)
        selectionUris = ArrayList(content.files)
        selectionConfirmed = false
        shared = null
        try {
            resumeAttachmentResult()
        } catch (_: RuntimeException) {
            clearAttachmentSelection()
            showNotice(getString(R.string.next_share_invalid))
        }
    }

    fun pickAttachments(photos: Boolean) {
        val c = chatController ?: return
        val peer = c.selectedId ?: return
        if (!draftSelectionCurrent(state.selectedId, draftPeer, peer, draftLoading) || routePermissionPending) return
        val identity = c.attachmentSelectionSession(peer) ?: return
        if (!c.canSendAttachment()) return
        selection = AttachmentSelectionSession(peer, c.attachmentSessionToken(), identity)
        retryRecordId = null
        if (!requestFileRoutePermissions(photos)) launchAttachmentPicker(photos)
    }

    private fun resumeAttachmentPicker() {
        val photos = pickAfterRoute ?: return
        if (chatController == null || routePermissionPending) return
        pickAfterRoute = null
        launchAttachmentPicker(photos)
    }

    private fun launchAttachmentPicker(photos: Boolean) {
        if (!selectionCurrent()) {
            clearAttachmentSelection()
            showNotice(text("notConnected"))
            return
        }
        try {
            attachmentPicker.launch(if (photos) AttachmentSelection.photosIntent(this) else AttachmentSelection.filesIntent())
        } catch (_: ActivityNotFoundException) {
            clearAttachmentSelection()
            showNotice(text("attachmentFailed"))
        }
    }

    private fun clearAttachmentSelection() {
        selection = null
        selectionUris = null
        selectionConfirmed = false
        retryRecordId = null
    }

    private fun selectionCurrent(): Boolean {
        val c = chatController ?: return false
        return selection?.accepts(c.selectedId, c.attachmentSessionToken(),
            c.attachmentSelectionSession(c.selectedId), c.canSendAttachment()) == true
    }
    private fun resumeAttachmentResult() {
        val c = chatController ?: return
        val uris = selectionUris ?: return
        val captured = selection
        selectionUris = null
        if (captured == null || !selectionCurrent()) {
            clearAttachmentSelection()
            showNotice(text("notConnected"))
            return
        }
        if (selectionConfirmed) {
            val retry = retryRecordId
            clearAttachmentSelection()
            if (retry == null) c.sendAttachments(captured.peer, captured.token, uris)
            else if (uris.size == 1) {
                c.retryAttachmentWithSelection(captured.peer, captured.token, captured.identity, retry, uris.single())
                    .whenComplete { _, failure ->
                        runOnUiThread { if (retryCurrent(c, captured)) retryFeedback(failure) }
                    }
            }
            else showNotice(text("attachmentRetrySelectAgain"))
        } else {
            attachmentPreview.launch(AttachmentSelection.result(uris)
                .setClass(this, NextAttachmentReviewActivity::class.java)
                .putExtra(NextAttachmentReviewActivity.RECIPIENT, c.selectedName))
        }
    }
    fun automaticPhotos(): Boolean? = try {
        GalleryPublisher.get(this).automatic()
    } catch (_: java.io.IOException) { null }

    fun setAutomaticPhotos(enabled: Boolean): Boolean = try {
        GalleryPublisher.get(this).automatic(enabled)
        true
    } catch (_: java.io.IOException) {
        showNotice(text("gallerySaveFailed"))
        false
    }

    fun saveToGallery(peer: String, record: AttachmentRecord) {
        if (galleryRecord != null || chatController?.selectedId != peer) return
        galleryPeer = peer
        galleryRecord = record
        if (needsGalleryPermission()) galleryPermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        else resumeGallerySave()
    }

    private fun needsGalleryPermission() = Build.VERSION.SDK_INT <= 28 &&
        checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED

    private fun resumeGallerySave() {
        val c = chatController ?: return
        val peer = galleryPeer ?: return
        val record = galleryRecord ?: return
        if (needsGalleryPermission()) return
        galleryPeer = null
        galleryRecord = null
        c.attachmentPath(peer, record).thenCompose { path ->
            GalleryPublisher.get(applicationContext).export(peer, record, path, true)
        }.whenComplete { _, error ->
            runOnUiThread { showNotice(text(if (error == null) "gallerySaved" else "gallerySaveFailed")) }
        }
    }

    fun attachmentAction(record: AttachmentRecord, action: String) {
        val c = chatController ?: return
        val peer = c.selectedId ?: return
        if (state.selectedId != peer) return
        if (action != "retry" && action != "retryBatch" && action != "reselect") {
            c.attachmentAction(peer, record.info.id, record.outgoing, action)
            return
        }
        val id = record.info.id
        val identity = c.attachmentSelectionSession(peer) ?: return
        val session = AttachmentSelectionSession(peer, c.attachmentSessionToken(), identity)
        val retry = c.attachmentRetryState(peer, id)
        if (retry == AttachmentBatchQueue.RetryState.RETRYING) return
        if (action == "retryBatch") {
            c.retryFailedAttachmentBatch(peer, session.token, id).whenComplete { result, failure ->
                runOnUiThread {
                    if (retryCurrent(c, session)) {
                        val feedback = if (failure == null) ChatController.attachmentRetryBatchFeedback(result)
                            else ChatController.attachmentError(failure)
                        showNotice(AndroidText.get(this, feedback))
                    }
                }
            }
            return
        }
        if (retry == AttachmentBatchQueue.RetryState.RETRIED || retry == AttachmentBatchQueue.RetryState.INELIGIBLE) return
        if (action == "reselect" || retry == AttachmentBatchQueue.RetryState.UNAVAILABLE) {
            selectReplacement(session, id)
            return
        }
        c.retryAttachment(peer, session.token, id).whenComplete { _, failure ->
            runOnUiThread {
                if (!retryCurrent(c, session)) return@runOnUiThread
                if (failure != null && ChatController.attachmentRetryNeedsSelection(failure)) selectReplacement(session, id)
                else retryFeedback(failure)
            }
        }
    }

    private fun retryCurrent(c: ChatController, captured: AttachmentSelectionSession) =
        !isDestroyed && chatController === c && state.selectedId == captured.peer &&
            captured.accepts(c.selectedId, c.attachmentSessionToken(), c.attachmentSelectionSession(captured.peer), c.canSendAttachment())

    private fun retryFeedback(failure: Throwable?) {
        showNotice(if (failure == null) text("attachmentRetryQueued") else AndroidText.get(this, ChatController.attachmentError(failure)))
    }

    private fun selectReplacement(session: AttachmentSelectionSession, id: String) {
        if (selection != null) return
        selection = session
        retryRecordId = id
        try {
            retryDocument.launch(arrayOf("*/*"))
        } catch (_: ActivityNotFoundException) {
            clearAttachmentSelection()
            showNotice(text("attachmentFailed"))
        }
    }

    private fun attachmentUri(peer: String, name: String): Uri = Uri.Builder()
        .scheme("content").authority("$packageName.attachments").appendPath(peer).appendPath(name).build()

    internal fun bindAttachmentThumbnail(peer: String, record: AttachmentRecord, receive: (Bitmap?) -> Unit): AutoCloseable {
        val c = chatController ?: return AutoCloseable {}
        if (c.selectedId != peer) return AutoCloseable {}
        var canceled = false
        var subscription: AutoCloseable? = null
        val pathLookup = c.attachmentPath(peer, record)
        pathLookup.whenComplete { path, error -> runOnUiThread {
            if (canceled || isDestroyed || chatController !== c || c.selectedId != peer) return@runOnUiThread
            if (error != null || path == null) receive(null)
            else subscription = attachmentThumbnails.value.bind(attachmentUri(peer, path.fileName.toString())) {
                if (!canceled && !isDestroyed && chatController === c && c.selectedId == peer) receive(it)
            }
        } }
        return AutoCloseable {
            canceled = true
            pathLookup.cancel(false)
            subscription?.close()
        }
    }

    fun openAttachment(record: AttachmentRecord) {
        if (!record.info.isPreviewablePhoto() && !record.info.canOpenExternally()) {
            saveAttachment(record); return
        }
        val c = chatController ?: return
        val peer = c.selectedId ?: return
        if (state.selectedId != peer) return
        c.attachmentPath(peer, record).whenComplete { path, error -> runOnUiThread {
            if (isDestroyed || chatController !== c || c.selectedId != peer || state.selectedId != peer) return@runOnUiThread
            if (error != null) { showNotice(text("attachmentUnavailable")); return@runOnUiThread }
            val uri = attachmentUri(peer, path.fileName.toString()).buildUpon().appendQueryParameter("name", record.info.name)
                .appendQueryParameter("mime", record.info.mime).build()
            try {
                val intent = if (record.info.isPreviewablePhoto()) Intent(this, PhotoActivity::class.java)
                    .setData(uri).putExtra("peer", peer).putExtra("record", record.encode())
                else Intent(Intent.ACTION_VIEW).setDataAndType(uri, record.info.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                intent.clipData = ClipData.newRawUri(AttachmentInfo.displayName(record.info.name), uri)
                startActivity(intent)
            } catch (_: ActivityNotFoundException) { showNotice(text("attachmentSaveBeforeOpening")) }
            catch (_: java.io.IOException) { showNotice(text("attachmentUnavailable")) }
        } }
    }
    fun saveAttachment(record: AttachmentRecord) {
        if (state.selectedId == null || state.selectedId != chatController?.selectedId) return
        exportPeer = state.selectedId; exportRecord = record
        try {
            export.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).setType(record.info.mime)
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE, AttachmentInfo.safeName(record.info.name)))
        } catch (_: ActivityNotFoundException) {
            clearAttachmentExport()
            showNotice(text("attachmentFailed"))
        }
    }

    private fun clearAttachmentExport() {
        exportPeer = null
        exportRecord = null
        exportUri = null
        exportFlags = 0
    }

    private fun resumeExport() {
        val c = chatController ?: return
        val peer = exportPeer ?: return
        val record = exportRecord ?: return
        val uri = exportUri ?: return
        val flags = exportFlags
        clearAttachmentExport()
        c.exportAttachment(peer, record, uri, flags).whenComplete { _, error ->
            runOnUiThread { if (error != null) showNotice(text("attachmentFailed")) }
        }
    }
    fun copyTransferDiagnostics(snapshot: IdentityVerification?) {
        val c = chatController
        if (c == null) { showNotice(text("notConnected")); return }
        if (snapshot == null || state.selectedId != snapshot.peerId || c.selectedId != snapshot.peerId ||
            !c.verificationCurrent(snapshot)) { showNotice(text("verificationConnectionChanged")); return }
        // Preserve the controller's diagnostic schema and privacy rules; do not attribute global values to a file.
        (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(
            ClipData.newPlainText(text("transferDiagnostics"), c.transferDiagnostics()))
        showNotice(text("diagnosticsCopied"))
    }
    fun verifyIdentity(snapshot: IdentityVerification) = verifyIdentityCode(snapshot, null)
    internal fun copyIdentityCode(snapshot: IdentityVerification) {
        if (chatController?.verificationCurrent(snapshot) != true || chatController?.selectedId != snapshot.peerId) {
            showNotice(text("verificationConnectionChanged"))
            return
        }
        copySensitiveText(this, text("verificationTitle"), snapshot.code.display())
        showNotice(text("verificationCopyDone"))
    }
    private fun verifyIdentityCode(snapshot: IdentityVerification, code: String?) {
        val c = chatController
        if (c == null || c.selectedId != snapshot.peerId || !c.verificationCurrent(snapshot)) {
            showNotice(text("verificationConnectionChanged")); return
        }
        if (code != null && !snapshot.code.matchesQr(code)) { showNotice(text("verificationMismatch")); return }
        c.verifyIdentity(snapshot, code) { success ->
            if (!isDestroyed) showNotice(text(if (success) "verificationDone" else "verificationConnectionChanged"))
        }
    }
    private fun beginIdentity(snapshot: IdentityVerification): Boolean {
        if (identityRequest != null || identityWorking) return false
        if (chatController?.selectedId != snapshot.peerId || chatController?.verificationCurrent(snapshot) != true) {
            showNotice(text("verificationConnectionChanged")); return false
        }
        identityRequest = snapshot
        state = state.copy(identityBusy = true)
        return true
    }
    fun scanIdentity(snapshot: IdentityVerification) {
        if (beginIdentity(snapshot)) try { identityScan.launch(Intent(this, NextQrScanActivity::class.java)) }
        catch (_: ActivityNotFoundException) { clearIdentityRequest(); showNotice(text("verificationReadFailed")) }
    }
    fun pickIdentityImage(snapshot: IdentityVerification) {
        if (beginIdentity(snapshot)) try { identityPhoto.launch(arrayOf("image/*")) }
        catch (_: ActivityNotFoundException) { clearIdentityRequest(); showNotice(text("verificationReadFailed")) }
    }
    fun saveIdentityQr(snapshot: IdentityVerification) {
        if (beginIdentity(snapshot)) try { identitySave.launch("wozai-safety-code.png") }
        catch (_: ActivityNotFoundException) { clearIdentityRequest(); showNotice(text("verificationReadFailed")) }
    }
    private fun clearIdentityRequest() {
        identityRequest = null; identityResult = null; identityImage = null; identityExport = null
        state = state.copy(identityBusy = false)
    }
    private fun resumeIdentityResult() {
        val c = chatController ?: return // Pickers may return before service rebind.
        val expected = identityRequest ?: return
        if (identityWorking) return
        if (c.selectedId != expected.peerId || !c.verificationCurrent(expected)) {
            clearIdentityRequest(); showNotice(text("verificationConnectionChanged")); return
        }
        identityResult?.let { code -> clearIdentityRequest(); verifyIdentityCode(expected, code); return }
        val imageUri = identityImage
        val saveUri = identityExport
        if (imageUri == null && saveUri == null) return
        identityWorking = true
        identityWorker.execute {
            var decoded: String? = null
            var saved = false
            try {
                if (imageUri != null) {
                    val bitmap = PhotoDecoder.decode(contentResolver, imageUri, 1024)
                    if (bitmap != null) try {
                        val pixels = IntArray(bitmap.width * bitmap.height)
                        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                        decoded = QrCodes.decode(pixels, bitmap.width, bitmap.height)
                    } finally { bitmap.recycle() }
                } else if (saveUri != null) {
                    val bitmap = identityQrBitmap(expected)
                    try { contentResolver.openOutputStream(saveUri)?.use { saved = bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } }
                    finally { bitmap.recycle() }
                }
            } catch (_: Exception) { /* Report unsupported images and provider failures below. */ }
            runOnUiThread {
                identityWorking = false
                if (isDestroyed || !expected.sameIdentity(identityRequest)) return@runOnUiThread
                if (saveUri != null) {
                    clearIdentityRequest()
                    showNotice(if (saved) getString(R.string.next_qr_saved) else text("verificationReadFailed"))
                } else if (decoded == null) {
                    clearIdentityRequest(); showNotice(text("verificationReadFailed"))
                } else {
                    identityImage = null; identityResult = decoded
                    resumeIdentityResult() // Recheck current roots and generation after decoding.
                }
            }
        }
    }
    fun setTheme(value: String) { AppAppearance.select(this, value); recreate() }
    fun setLanguage(value: String) { AppLanguage.select(this, value); if (Build.VERSION.SDK_INT < 33) recreate() }
    internal fun useDynamicColors(enabled: Boolean) {
        dynamicColors = enabled && Build.VERSION.SDK_INT >= 31
        getSharedPreferences("ui", MODE_PRIVATE).edit().putBoolean("nextDynamicColor", dynamicColors).apply()
        if (LauncherIcon.read(this) == LauncherIcon.FOLLOW) LauncherIcon.select(this, LauncherIcon.FOLLOW, accent)
    }
    internal fun setAccent(value: NextAccent, vivid: Boolean) {
        vividAccent = vivid
        accent = value
        getSharedPreferences("ui", MODE_PRIVATE).edit().putString("nextAccent", value.name).putBoolean("vividAccent", vivid).apply()
        if (LauncherIcon.read(this) == LauncherIcon.FOLLOW) LauncherIcon.select(this, LauncherIcon.FOLLOW, accent)
    }
    fun chooseFolder() {
        try { folder.launch(AttachmentLocations.directoryPicker(AttachmentLocations.get(this).directory())) }
        catch (_: Exception) { showNotice(text("receiveFolderUnavailable")) }
    }
    fun stopFolder() { try { AttachmentLocations.get(this).stopDirectory(); refresh() } catch (_: Exception) { showNotice(text("receiveFolderUnavailable")) } }
    fun openAvatar() { startActivity(Intent(this, AvatarActivity::class.java)) }
    fun avatarRoot(peer: String?): String? = if (peer == null) chatController?.localAvatarRoot() else chatController?.avatarRoot(peer)
    fun openAppSettings() { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
    fun text(key: String, vararg args: Any): String = AndroidText.get(this, key, *args)
    fun clearNotice() { notice = ""; state = state.copy(notice = "") }
    internal fun showNotice(value: String) { if (!isDestroyed) { notice = value; state = state.copy(notice = value) } }

    private fun requestFileRoutePermissions(photos: Boolean): Boolean {
        val c = chatController ?: return false
        if (!resumed || !c.canSendAttachment() || !c.directAvailable() || pending != null || routePermissionPending) return false
        val prefs = getSharedPreferences("ui", MODE_PRIVATE)
        if (prefs.getBoolean("fileRoutePermissionsAsked", false)) return false
        val required = when {
            Build.VERSION.SDK_INT >= 33 -> listOf(Manifest.permission.NEARBY_WIFI_DEVICES)
            Build.VERSION.SDK_INT >= 31 -> listOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
            else -> listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        val missing = required.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        prefs.edit().putBoolean("fileRoutePermissionsAsked", true).apply()
        if (missing.isEmpty()) return false
        routePermissionPending = true
        pickAfterRoute = photos
        return try {
            routePermissions.launch(required.toTypedArray())
            true
        } catch (_: RuntimeException) {
            routePermissionPending = false
            pickAfterRoute = null
            false
        }
    }

    fun visibleMessages(peer: String?, ids: List<String>) { visiblePeer = peer; visibleIds = ids }
    private val readTick = object : Runnable {
        override fun run() {
            if (!resumed) return
            val c = chatController
            val eligible = hasWindowFocus() && !getSystemService(KeyguardManager::class.java).isKeyguardLocked &&
                c != null && visiblePeer == c.selectedId && c.canObserveMessages(visiblePeer)
            val ready = visibility.update(visiblePeer, visibleIds, eligible, System.nanoTime())
            if (ready.isNotEmpty()) c?.observedMessages(visiblePeer, ready)
            main.postDelayed(this, 250)
        }
    }
}
