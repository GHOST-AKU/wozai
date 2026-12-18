package dev.ghost.nearbyim;

import android.content.*;
import android.os.*;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.database.Cursor;
import java.nio.file.*;
import dev.ghost.nearbyim.core.*;
import dev.ghost.nearbyim.storage.TrustPolicy;
import dev.ghost.nearbyim.i18n.*;
import dev.ghost.nearbyim.transport.*;
import java.io.*;
import java.security.GeneralSecurityException;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Mutable UI state stays on main; all database work runs on one ordered executor. */
public final class ChatController implements TransportListener {
    public interface Hooks {
        void onChanged();
        default void onIncomingMessage(IncomingMessage message) {}
    }
    public final String localId;
    public String nickname;
    public UiText lanInfo = UiText.of("notStarted"), bluetoothInfo = UiText.of("notStarted"), status = UiText.of("initialStatus"), error = UiText.EMPTY;
    public boolean lanRunning, bluetoothRunning, lanListening, bluetoothListening, lanSearching, bluetoothSearching, connecting;
    public boolean directRunning, directListening, directSearching;
    public UiText directInfo=UiText.of("notStarted"),routeNotice=UiText.EMPTY;
    public volatile boolean connected;
    public int sessionMode;
    public volatile String connectedPeerId, selectedId;
    public String selectedName, approvalId, approvalName;
    public String openedPrivateChat;
    private String openedPrivateGeneration;
    public record PrivateProof(String root, String generation) {}
    public record IncomingMessage(String peer, String name, String id, String body, boolean attachment, String generation) {}

    public String savedMessageId, savedMessagePeer, savedMessageBody;
    public boolean savingMessage;
    public final LinkedHashMap<String, Peer> peers = new LinkedHashMap<>();
    public List<ChatStore.Message> messages = new ArrayList<>();
    public List<ChatStore.Conversation> conversations = new ArrayList<>();
    public List<ChatStore.TrustedDevice> trustedDevices = new ArrayList<>();
    private Map<String,String> verifiedRoots=new HashMap<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService storage;
    private final SharedPreferences preferences;
    private volatile boolean readReceiptsEnabled;
    private volatile long readPolicyRevision;
    private boolean flushingReads;
    private final java.util.concurrent.atomic.AtomicBoolean readPolicyNoticeQueued=new java.util.concurrent.atomic.AtomicBoolean();
    private final ChatStore store;
    private final LanTransport lan;
    private final BluetoothTransport bluetooth;
    private final WifiDirectTransport direct;
    private final DeviceIdentity identity;
    private final CompletableFuture<byte[]> noiseIdentity;
    private final TrustPolicy trust;
    private final Hooks hooks;
    private Runnable observer, reconnectTimeout;
    private boolean refreshingHistory, refreshHistoryAgain;
    private int historyLimit = 200;
    public boolean hasOlderMessages, loadingHistory;

    private void resetHistory() {
        messages = new ArrayList<>();
        historyLimit = 200;
        hasOlderMessages = loadingHistory = false;
    }

    public void loadOlderMessages(String peer) {
        if (hub != this) { hub.loadOlderMessages(peer); return; }
        if (!Objects.equals(peer, selectedId) || loadingHistory || !hasOlderMessages) return;
        if (messages.isEmpty()) return;
        List<ChatStore.Message> current = messages;
        loadingHistory = true;
        historyLimit += 100;
        int limit = historyLimit;
        changed();
        db(() -> {
            List<ChatStore.Message> page = store.messagesBefore(peer, current.get(0), 101);
            boolean older = page.size() > 100;
            if (older) page.remove(0);
            page.addAll(current);
            main.post(() -> {
                if (destroyed || !peer.equals(selectedId) || historyLimit != limit || messages != current) return;
                messages = page;
                hasOlderMessages = older;
                loadingHistory = false;
                changed();
            });
        }, null, () -> loadingHistory = false);
        // If a refresh started with the previous limit its result will be discarded.
        if (refreshingHistory) refreshHistoryAgain = true;
    }
    private volatile FramedSession active;
    private volatile ClientAttachmentTransfers transfers;
    private volatile AutomaticFileRoutes fileRoutes;
    private record PendingFile(FramedSession wire,FileRoutePacket control,TransferPacket transfer,FileLinkPacket link){}
    private final ArrayBlockingQueue<PendingFile> pendingFiles=new ArrayBlockingQueue<>(8);
    private volatile CompletableFuture<Void> filePauseStopped=CompletableFuture.completedFuture(null);
    private volatile AvatarSync avatarSync;
    private volatile boolean avatarPreparing;
    private record PendingAvatar(FramedSession wire,AvatarPacket packet){}
    private final ArrayBlockingQueue<PendingAvatar> pendingAvatars=new ArrayBlockingQueue<>(8);
    private final AndroidAvatars.Listener avatarListener;
    private volatile long attachmentToken;
    private long attachmentRetryRevision;
    private final Map<String,CompletableFuture<?>> attachmentRetryRequests=new HashMap<>();
    private final Map<String,Integer> retryingAttachments=new HashMap<>();
    private CompletableFuture<Void> attachmentsStopped=CompletableFuture.completedFuture(null);
    private CompletableFuture<ClientAttachmentTransfers> attachmentsPreparing;
    private final ContentResolver resolver;
    private final Context applicationContext;
    private volatile TransferStorageBudget attachmentStorage;
    public record AttachmentProgress(AttachmentRecord record, TransferProgress measurement) {}
    private final Map<String,AttachmentProgress> transferProgress = new HashMap<>();
    private final Map<String,Set<Consumer<AttachmentProgress>>> progressObservers = new HashMap<>();
    private boolean scopedAttachmentProgress;
    private boolean messageEventsEnabled;
    private boolean readingReaction;
    private String pendingReactionId;

    public void enableMessageEvents() { messageEventsEnabled = true; }

    // Drain one saved version per ACK. A replacement has its own event ID, so a
    // late ACK cannot discard the newer choice. Never replay to another root.
    private String inflight;
    private boolean loadingQueue, drainAgain;

    private void flushOutbox() {
        FramedSession wire = active;
        if (!messageEventsEnabled || wire == null || !connected || inflight != null) return;
        if (loadingQueue) { drainAgain = true; return; }
        loadingQueue = true;
        drainAgain = false;
        String peer = connectedPeerId;
        Frame[] queued = new Frame[1];
        db(() -> queued[0] = store.nextQueued(peer,wire.remotePublicKey(),wire.mutationsActive()), () -> {
            loadingQueue = false;
            if (wire != active || queued[0] == null) {
                if (drainAgain || wire != active) flushOutbox();
                return;
            }
            Frame frame = queued[0];
            if (frame.type == Frame.REPLY_V1 && !wire.messageEventsActive())
                frame = new Frame(Frame.TEXT,frame.id,frame.body.substring(37),frame.timestamp);
            if (!wire.send(frame)) { fail(UiText.of("sendInterrupted")); return; }
            String event = inflight = frame.id;
            main.postDelayed(() -> {
                if (active == wire && event.equals(inflight)) closeActive(UiText.of("peerUnresponsive"));
            }, 30000);
        }, () -> loadingQueue = false);
    }

    public boolean canMutate() { return canSend() && active.mutationsActive(); }

    public boolean changeText(String peer, String id, String replacement) {
        if (!Objects.equals(selectedId,peer) || !canMutate()) return false;
        return sendFrame(new Frame(replacement == null ? Frame.RECALL_V1 : Frame.EDIT_V1,
            UUID.randomUUID().toString(), id + (replacement == null ? "" : replacement),
            System.currentTimeMillis()), null);
    }

    public boolean queueOffline(String peer, String body, String draft, String reference) {
        String root = rememberedRoot(peer);
        if (!messageEventsEnabled || root == null || savingMessage || !Objects.equals(peer,selectedId)
            || !TextLimits.canSend(body,TextLimits.LEGACY_BYTES)) return false;
        Frame frame = new Frame(reference == null ? Frame.TEXT : Frame.REPLY_V1,
            UUID.randomUUID().toString(), reference == null ? body : reference+body,System.currentTimeMillis());
        try { ProtocolV4.encode(frame,TextLimits.LEGACY_BYTES); } catch (IOException invalid) { return false; }
        return enqueueText(peer,selectedName,root,frame,draft);
    }

    private boolean enqueueText(String peer, String name, String root, Frame frame, String draft) {
        savingMessage = true;
        changed();
        boolean[] saved = new boolean[1];
        db(() -> saved[0] = store.enqueue(peer,name,root,frame), () -> {
            savingMessage = false;
            if (!saved[0]) { fail(UiText.of("invalidMessage")); return; }
            if (draft != null) {
                hub.savedMessageId = frame.id;
                hub.savedMessagePeer = peer;
                hub.savedMessageBody = draft;
            }
            changed();
            refresh();
            hub.session(peer).flushOutbox();
        }, () -> savingMessage = false);
        return true;
    }

    private void flushReaction() {
        FramedSession wire = active;
        if (readingReaction || pendingReactionId != null || wire == null || !wire.messageEventsActive() || !connected) return;
        String peer = connectedPeerId;
        String root = wire.remotePublicKey();
        readingReaction = true;
        Frame[] next = new Frame[1];
        db(() -> next[0] = store.pendingReaction(peer, root), () -> {
            readingReaction = false;
            if (wire != active) { flushReaction(); return; }
            if (next[0] == null) return;
            if (wire.send(next[0])) pendingReactionId = next[0].id;
            else fail(UiText.of("sendInterrupted"));
        }, () -> readingReaction = false);
    }
    private final ThreadPoolExecutor fileSelection=new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(2),r->{Thread t=new Thread(r,"attachment-document");t.setDaemon(true);return t;},new ThreadPoolExecutor.AbortPolicy());
    private final ConcurrentHashMap<AttachmentSource,Long> selectingSources=new ConcurrentHashMap<>();
    private final Set<StreamConnection> waitingForNoise=new HashSet<>();
    private Frame remoteHello;
    private volatile TrustPolicy.Authorization authorization;
    private int connectingMode;
    private String expectedPeerId, outgoingBluetoothAddress, lanReconnectId,activeBluetoothAddress;
    private boolean ownedAutomaticDiscovery;
    private boolean rememberOutgoing, openOutgoingChat;
    private String expectedAutomaticRoot;
    private volatile boolean destroyed;

    // Only the service controller listens and owns identity, history and storage.
    // Each extra LAN connection has its own handshake, receipts and file routes.
    private final ChatController hub;
    private final List<ChatController> lanes = new ArrayList<>();

    public ChatController session(String peer) {
        if (peer != null) for (ChatController lane : hub.lanes)
            if (peer.equals(lane.connectionPeer())) return lane;
        return hub;
    }
    public ChatController focused() { return session(hub.selectedId); }
    public Set<String> connectedPeers() {
        Set<String> result = new HashSet<>();
        for (ChatController lane : hub.lanes) if (lane.connected) result.add(lane.connectedPeerId);
        return result;
    }
    public ChatController approvalSession() {
        for (ChatController lane : hub.lanes) if (lane.approvalId != null) return lane;
        return hub;
    }
    public boolean canAddSession() {
        if (!messageEventsEnabled) return active == null && !connecting;
        for (ChatController lane : hub.lanes)
            if (lane.connecting || lane.active != null && !lane.connected) return false;
        return connectedPeers().size() < 4;
    }
    private ChatController available(int mode) {
        if (hub != this || !messageEventsEnabled) return this;
        if (!canAddSession()) return null;
        if (active == null && !savingMessage) return this;
        if (mode != Peer.LAN) return null;
        for (ChatController lane : lanes)
            if (lane != this && lane.active == null && !lane.savingMessage) return lane;
        if (lanes.size() >= 4) return null;
        return new ChatController(applicationContext,hooks,this);
    }

    public ChatController(Context context, Hooks hooks) { this(context,hooks,null); }
    private ChatController(Context context, Hooks hooks, ChatController owner) {
        hub = owner == null ? this : owner;
        hub.lanes.add(this);
        storage = owner == null ? Executors.newSingleThreadExecutor() : owner.storage;
        trust = owner == null ? new TrustPolicy() : owner.trust;
        noiseIdentity = owner == null ? new CompletableFuture<>() : owner.noiseIdentity;
        this.hooks = hooks;applicationContext=context.getApplicationContext();resolver=applicationContext.getContentResolver();preferences = context.getSharedPreferences("identity", Context.MODE_PRIVATE);
        readReceiptsEnabled=preferences.getBoolean("readReceipts",true);
        String id = preferences.getString("id", null);
        boolean existingIdentity = id != null;
        if (id == null) { id = UUID.randomUUID().toString(); preferences.edit().putString("id", id).apply(); }
        localId = id; nickname = preferences.getString("nickname", null);
        if (nickname == null) { nickname = AndroidText.initialNickname(context, existingIdentity); preferences.edit().putString("nickname", nickname).apply(); }
        DeviceIdentity loaded = null;
        try { loaded = owner == null ? AndroidIdentity.load() : owner.identity; }
        catch (GeneralSecurityException | RuntimeException e) { error = UiText.of("identityUnavailableRestart"); }
        identity = loaded;
        avatarListener=root->main.post(()->{
            if(!destroyed&&identity!=null&&identity.publicKey().equals(root)&&avatarSync!=null)avatarSync.localChanged();
        });
        if (owner == null) {
            if(identity!=null)storage.execute(()->{try{noiseIdentity.complete(AndroidNoiseIdentity.load(applicationContext,identity));}catch(Exception failure){noiseIdentity.completeExceptionally(failure);main.post(()->{if(!destroyed)fail(UiText.of("identityUnavailableRestart"));});}});
            else noiseIdentity.completeExceptionally(new IOException("Device identity unavailable"));
        }
        store = owner == null ? new ChatStore(context) : owner.store; lan = new LanTransport(context, this); bluetooth = new BluetoothTransport(context, this);direct=new WifiDirectTransport(context,this);
        if (owner != null) {
            readReceiptsEnabled = owner.readReceiptsEnabled;
            lanRunning = owner.lanRunning;
            attachmentStorage = owner.attachmentStorage;
            trustedDevices = owner.trustedDevices;
            verifiedRoots = owner.verifiedRoots;
            selectedId = owner.selectedId;
            selectedName = owner.selectedName;
            scopedAttachmentProgress = messageEventsEnabled = true;
            AndroidAvatars.get(applicationContext).listen(avatarListener);
            return;
        }
        if(identity!=null)db(()->store.invalidateLocalVerifications(identity.publicKey()),null);
        try{attachmentStorage=new TransferStorageBudget(store.attachmentsRoot(),preferences.getLong("attachmentQuota",TransferStorageBudget.DEFAULT_QUOTA));}catch(IOException error){this.error=attachmentError(error);}
        db(store::recoverPending, null); refresh();
        AndroidAvatars.get(applicationContext).listen(avatarListener);
    }
    public void observe(Runnable observer) { this.observer = observer; if (observer != null) observer.run(); }
    /** An older Activity can stop after its successor has subscribed. */
    public void unobserve(Runnable observer) { if (this.observer == observer) this.observer = null; }
    private void changed() { if (!destroyed) { if (this != hub) { hub.changed(); return; } hooks.onChanged(); if (observer != null) observer.run(); } }
    public boolean needsForeground() { return lanRunning || bluetoothRunning || connecting || active != null; }
    public boolean hasSession() { return active != null; }
    public boolean bluetoothAvailable() { return bluetooth.available(); }
    public boolean bluetoothEnabled() { return bluetooth.enabled(); }
    public boolean directAvailable() { return direct.available(); }
    public boolean directEnabled() { return direct.enabled(); }
    public static String modeKey(int mode) { return mode==Peer.BLUETOOTH?"bluetooth":"lan"; }
    private String transportKey() { return sessionMode==Peer.BLUETOOTH?"bluetooth":"lan"; }
    public boolean searching(int mode) { return mode==Peer.LAN?lanSearching:mode==Peer.BLUETOOTH&&bluetoothSearching; }
    public boolean listening(int mode) { return mode==Peer.LAN?lanListening:mode==Peer.BLUETOOTH&&bluetoothListening; }
    public UiText info(int mode) { return mode==Peer.LAN?lanInfo:bluetoothInfo; }
    public boolean canObserveMessages(String peer){FramedSession wire=active;return readReceiptsEnabled&&(wire==null||!Objects.equals(connectedPeerId,peer)||wire.readReceiptsActive());}
    public boolean readReceiptsEnabled(){return readReceiptsEnabled;}
    public void setReadReceiptsEnabled(boolean enabled){
        for (ChatController lane : lanes) if (lane != this) lane.setReadReceiptsEnabled(enabled);
        if(readReceiptsEnabled==enabled)return;
        readReceiptsEnabled=enabled;long revision=++readPolicyRevision;FramedSession wire=active;
        // Revocation is immediate; enabling waits for the durable preference and outbox cleanup.
        if(wire!=null)wire.setReadReceiptsEnabled(false);
        db(()->{if(!enabled)store.clearPendingReads();if(!preferences.edit().putBoolean("readReceipts",enabled).commit())throw new IllegalStateException("Read preference save failed");},()->{
            if(readPolicyRevision!=revision)return;
            if(active!=null)active.setReadReceiptsEnabled(enabled);changed();flushReadReceipts();
        },()->{readReceiptsEnabled=false;if(active!=null)active.setReadReceiptsEnabled(false);});changed();
    }
    public void observedMessages(String peer,List<String> ids){
        if (!Objects.equals(selectedId, peer)) return;
        queueObserved(peer, ids);
    }
    public void observedNotification(String peer, String generation, List<String> ids) {
        if (this == hub && session(peer) != this) { session(peer).observedNotification(peer,generation,ids); return; }
        if (matchesNotificationSession(peer, generation)) queueObserved(peer, ids);
    }
    private void queueObserved(String peer, List<String> ids) {
        if (peer == null || ids.isEmpty() || !canObserveMessages(peer)) return;
        long revision=readPolicyRevision;List<String> batch=new ArrayList<>(ids.subList(0,Math.min(32,ids.size())));
        db(()->{if(readReceiptsEnabled&&readPolicyRevision==revision)store.observed(peer,batch);},this::flushReadReceipts);
    }
    private void flushReadReceipts(){
        FramedSession wire=active;String peer=connectedPeerId;if(flushingReads||peer==null||wire==null||!wire.readReceiptsActive())return;
        flushingReads=true;List<String> ids=new ArrayList<>();
        db(()->ids.addAll(store.pendingReads(peer)),()->{flushingReads=false;if(active==wire&&Objects.equals(peer,connectedPeerId)&&wire.readReceiptsActive()&&!ids.isEmpty())wire.sendReadReceipts(ids);else if(active!=wire)flushReadReceipts();},()->flushingReads=false);
    }
    public void setNickname(String name) {
        String clean = name.trim();
        try { Protocol.write(new ByteArrayOutputStream(), new Frame(Frame.HELLO, localId, clean, 1)); }
        catch (IOException e) { fail(UiText.of("invalidNickname")); return; }
        for (ChatController lane : lanes) lane.nickname = clean;
        preferences.edit().putString("nickname", clean).apply(); changed();
    }
    public void start(int mode) {
        if (mode == Peer.LAN) for (ChatController lane : lanes) if (lane != this) lane.lanRunning = true;
        if (identity == null) { fail(UiText.of("identityUnavailable")); return; }
        error = UiText.EMPTY;
        if (mode == Peer.LAN) { if (lanRunning) return; lanRunning = true; lanListening = false; lanInfo = UiText.of("starting"); lan.start(localId, nickname); }
        else if (mode == Peer.BLUETOOTH) { if (bluetoothRunning) return; bluetoothRunning = true; bluetoothListening = false; bluetoothInfo = UiText.of("starting"); bluetooth.start(); }
        else { fail(UiText.of("invalidTransport")); return; }
        changed();
    }
    public void stop(int mode) {
        for (ChatController lane : lanes) if (lane != this) lane.stop(mode);
        if (active != null && sessionMode == mode) closeActive(UiText.of("connectionEnded"));
        if (connecting && connectingMode == mode) cancelOutgoing();
        if (mode == Peer.LAN) { lan.stop(); lanRunning = false; lanListening = false; lanSearching = false; lanInfo = UiText.of("notStarted"); }
        else if(mode==Peer.BLUETOOTH) { bluetooth.stop(); bluetoothRunning = false; bluetoothListening = false; bluetoothSearching = false; bluetoothInfo = UiText.of("notStarted"); }
        peers.entrySet().removeIf(entry -> entry.getValue().mode == mode); changed();
    }
    public void stopAll() { stop(Peer.LAN); stop(Peer.BLUETOOTH); }
    public void search(int mode) {
        if (!running(mode)) { fail(UiText.of("startReceptionFirst")); return; }
        if (connecting) { fail(UiText.of("pleaseWaitConnecting")); return; }
        error = UiText.EMPTY; peers.entrySet().removeIf(entry -> entry.getValue().mode == mode);
        if (mode == Peer.LAN) lan.discover(); else bluetooth.scan(); changed();
    }
    public void stopSearch(int mode) {
        if (mode == Peer.LAN) {
            if (lanReconnectId != null && connectingMode==mode) { cancelOutgoing(); status = UiText.of("connectionAttemptStopped"); }
            lan.stopSearch();
        } else if(mode==Peer.BLUETOOTH) bluetooth.stopSearch();
        changed();
    }
    public boolean running(int mode) { return mode == Peer.LAN ? lanRunning : mode == Peer.BLUETOOTH && bluetoothRunning; }
    private ChatStore.TrustedDevice trustedDevice(String peerId) {
        for (ChatStore.TrustedDevice device : trustedDevices) if (Objects.equals(device.id, peerId)) return device;
        return null;
    }
    public boolean isTrusted(String peerId) { return peerId != null && trustedDevice(peerId) != null; }
    public String localAvatarRoot() { return identity==null?null:identity.publicKey(); }
    /** Only a proven session root or a persisted contact root can select an avatar. */
    public String avatarRoot(String peerId) {
        if(peerId==null)return null;
        FramedSession wire=active;TrustPolicy.Authorization grant=authorization;
        if(connected&&Objects.equals(peerId,connectedPeerId)&&wire!=null&&wire.isReady()&&wire.endToEndEncrypted()&&grant!=null&&trust.canVerify(grant))return grant.publicKey;
        ChatStore.TrustedDevice device=trustedDevice(peerId);return device==null?null:device.publicKey;
    }
    public int preferredMode(String peerId) { ChatStore.TrustedDevice device = trustedDevice(peerId); return device == null || device.mode != Peer.BLUETOOTH ? Peer.LAN : Peer.BLUETOOTH; }
    public boolean isTrustedPeer(Peer peer) {
        if (peer.peerId != null) return isTrusted(peer.peerId);
        return trustedIdAtAddress(peer.bluetoothAddress) != null;
    }
    private String trustedIdAtAddress(String address) {
        if (address == null) return null;
        for (ChatStore.TrustedDevice device : trustedDevices) if (address.equals(device.bluetoothAddress)) return device.id;
        return null;
    }
    public void connect(Peer peer) { connect(peer, true); }
    public void connect(Peer peer, boolean remember) { dialPeer(peer, remember, false); }
    public void requestPrivateChat(Peer peer, boolean remember) {
        String id = peer.peerId == null ? trustedIdAtAddress(peer.bluetoothAddress) : peer.peerId;
        ChatController lane = connectedPeers().contains(id) ? session(id) : available(peer.mode);
        if (lane == null) fail(UiText.of("busy")); else lane.dialPeer(peer, remember, true);
    }
    private void dialPeer(Peer peer, boolean remember, boolean openChat) {
        String expected = peer.peerId == null ? trustedIdAtAddress(peer.bluetoothAddress) : peer.peerId;
        if (openChat && connected && expected != null && expected.equals(connectedPeerId)) {
            if (remoteHello != null && active != null && active.isReady()) openPrivateChat(remoteHello, active);
            changed();
            return;
        }
        boolean started = openChat ? beginConnect(peer.mode, expected, remember, peer.bluetoothAddress, null, true)
                : beginConnect(peer.mode, expected, remember, peer.bluetoothAddress);
        if (!started) return;
        if (peer.mode == Peer.LAN) lan.connect(peer.host, peer.port); else bluetooth.connect(peer.bluetoothAddress);
    }
    public void connectAddress(String address) { connectAddress(address, true); }
    public void connectAddress(String address, boolean remember) { dialAddress(address, remember, false); }
    public void requestPrivateAddress(String address, boolean remember) {
        ChatController lane = available(Peer.LAN);
        if (lane == null) fail(UiText.of("busy")); else lane.dialAddress(address, remember, true);
    }
    private void dialAddress(String address, boolean remember, boolean openChat) {
        try {
            LocalEndpoint endpoint = LocalEndpoint.parse(address);
            if (beginConnect(Peer.LAN, null, remember, null, null, openChat)) lan.connect(endpoint.address, endpoint.port);
        } catch (LocalizedIllegalArgumentException e) { fail(e.text); }
    }
    public String connectionPeer() { return remoteHello != null ? remoteHello.id : expectedPeerId; }
    public String rememberedRoot(String peerId) {
        ChatStore.TrustedDevice device = trustedDevice(peerId);
        return device == null ? null : device.publicKey;
    }
    public PrivateProof privateProof(String peerId) {
        FramedSession wire = active;
        TrustPolicy.Authorization grant = authorization;
        if (wire == null || grant == null || !Objects.equals(grant.peerId, peerId) ||
                grant.decision == TrustPolicy.Decision.IDENTITY_CHANGED) return null;
        String generation = wire.connectionGeneration();
        return wire.isReady() || Objects.equals(openedPrivateGeneration, generation)
                ? new PrivateProof(grant.publicKey, generation) : null;
    }
    public void reconnect(String peerId) {
        if (connected && Objects.equals(peerId, connectedPeerId)) return;
        ChatStore.TrustedDevice device = trustedDevice(peerId);
        if (device == null) { fail(UiText.of("notRemembered")); return; }
        if (device.mode == Peer.BLUETOOTH && device.bluetoothAddress == null) { fail(UiText.of("noBluetoothAddress")); return; }
        if (connectedPeers().contains(peerId)) return;
        int mode = preferredMode(peerId);
        ChatController lane = available(mode);
        if (lane == null) fail(UiText.of("busy")); else lane.reconnectDevice(device,mode,false);
    }

    public boolean canReconnectAutomatically(String peerId, int mode) {
        ChatStore.TrustedDevice device = trustedDevice(peerId);
        if (device == null || !running(mode) || connecting || (connected && Objects.equals(peerId, connectedPeerId))) return false;
        if (mode == Peer.BLUETOOTH && (device.bluetoothAddress == null || !bluetooth.enabled())) return false;
        if (messageEventsEnabled) return !connectedPeers().contains(peerId) && canAddSession() &&
            (mode == Peer.LAN || hub.active == null);
        return active == null || canYieldPrivateSession();
    }
    public boolean canYieldPrivateSession() {
        FramedSession wire = active;
        return connected && wire != null && wire.isReady() && !savingMessage &&
                !hasActiveAttachments() && !wire.hasOutstandingText();
    }
    public boolean reconnectAutomatically(String peerId, int mode) {
        if (!canReconnectAutomatically(peerId, mode)) return false;
        ChatStore.TrustedDevice device = trustedDevice(peerId);
        if (messageEventsEnabled) {
            ChatController lane = hub.available(mode);
            return lane != null && lane.reconnectDevice(device,mode,true);
        }
        if (active != null) disconnectPrivately();
        return reconnectDevice(device, mode, true);
    }
    public void cancelAutomaticReconnect(String peerId) {
        for (ChatController lane : lanes) if (lane != this) lane.cancelAutomaticReconnect(peerId);
        if (expectedAutomaticRoot != null && connecting && Objects.equals(peerId, expectedPeerId)) disconnectPrivately();
    }
    private boolean reconnectDevice(ChatStore.TrustedDevice device, int mode, boolean automatic) {
        if (!beginConnect(mode, device.id, true, device.bluetoothAddress, automatic ? device.publicKey : null, false)) return false;
        if (mode == Peer.BLUETOOTH) { bluetooth.connect(device.bluetoothAddress); return true; }
        // Current observations are endpoint hints only. Automatic attempts require the saved root in the handshake.
        if (hub != this || automatic && lan.discovering()) for (Peer candidate : hub.peers.values()) {
            if (candidate.mode == Peer.LAN && device.id.equals(candidate.peerId)) {
                lan.connect(candidate.host, candidate.port);
                return true;
            }
        }
        lanReconnectId = device.id;
        status = UiText.of("findingRemembered");
        reconnectTimeout = () -> {
            if (lanReconnectId == null) return;
            cancelOutgoing();
            if (!automatic) stopSearch(mode);
            status = UiText.of("connectionUnavailable");
            if (automatic) changed();
            else fail(UiText.of("rememberedPeerNotFound"));
        };
        main.postDelayed(reconnectTimeout, 12000);
        if (!automatic || !lan.discovering()) {
            ownedAutomaticDiscovery = automatic;
            peers.entrySet().removeIf(entry -> entry.getValue().mode == mode);
            lan.discover();
        }
        changed();
        return true;
    }
    private boolean beginConnect(int mode, String expected, boolean remember, String bluetoothAddress) {
        return beginConnect(mode, expected, remember, bluetoothAddress, null, false);
    }
    private boolean beginConnect(int mode, String expected, boolean remember, String bluetoothAddress,
                                 String automaticRoot, boolean openChat) {
        if (mode!=Peer.LAN&&mode!=Peer.BLUETOOTH) { fail(UiText.of("invalidTransport")); return false; }
        if (active != null || connecting) { fail(UiText.of("busy")); return false; }
        if (identity == null) { fail(UiText.of("identityUnavailable")); return false; }
        if (!running(mode)) { fail(UiText.of("startModeReceptionFirst")); return false; }
        expectedPeerId = expected;
        expectedAutomaticRoot = automaticRoot;
        openOutgoingChat = openChat;
        rememberOutgoing = remember;
        outgoingBluetoothAddress = bluetoothAddress;
        routeNotice=UiText.EMPTY;
        connecting = true; connectingMode = mode; sessionMode = mode; error = UiText.EMPTY; status = UiText.of("connecting"); changed(); return true;
    }
    private void clearReconnectWait() {
        lanReconnectId = null;
        if (reconnectTimeout != null) { main.removeCallbacks(reconnectTimeout); reconnectTimeout = null; }
        if (ownedAutomaticDiscovery) { ownedAutomaticDiscovery = false; lan.stopSearch(); }
    }
    private void cancelOutgoing() {
        clearReconnectWait(); lan.cancelConnect(); bluetooth.cancelConnect();
        for(StreamConnection connection:waitingForNoise)close(connection);waitingForNoise.clear();
        connecting = false; expectedPeerId = null; expectedAutomaticRoot = null; openOutgoingChat = false;
        outgoingBluetoothAddress = null; rememberOutgoing = false;
    }
    public void revokeTrust(String peerId) {
        if (peerId == null) return;
        if (session(peerId) != this) {
            ChatController lane = session(peerId);
            lane.disconnectPrivately();
            attachmentsStopped = CompletableFuture.allOf(attachmentsStopped,lane.attachmentsStopped);
        }
        trust.revoke(peerId);
        verifiedRoots.remove(peerId);
        trustedDevices = new ArrayList<>(trustedDevices);
        trustedDevices.removeIf(device -> device.id.equals(peerId));
        for (ChatController lane : lanes) lane.trustedDevices = trustedDevices;
        if (remoteHello != null && peerId.equals(remoteHello.id)) {
            trust.cancel(authorization);
            closeActive(UiText.of("trustRevokedReconnect"));
        }
        if (connecting && peerId.equals(expectedPeerId)) {
            if (active != null) closeActive(UiText.of("trustRevokedCanceled"));
            else { cancelOutgoing(); status = UiText.of("trustRevokedCanceled"); }
        }
        db(()->store.revokeTrust(peerId),this::refresh);
        attachmentsStopped=attachmentsStopped.handle((value,failure)->null).thenRunAsync(()->{try{for(AttachmentRecord record:AttachmentTransferV2.cancelPending(store.attachmentDirectory(peerId)))store.attachment(peerId,peerId,record);AndroidAttachmentSource.releaseUnusedGrants(applicationContext);}catch(IOException failure){throw new CompletionException(failure);}},storage);
        attachmentsStopped.whenComplete((value,failure)->main.post(()->{if(!destroyed){if(failure!=null)fail(attachmentError(failure));refresh();}}));changed();
    }
    public void onPeer(Peer peer) {
        if (destroyed || peer.mode!=Peer.LAN&&peer.mode!=Peer.BLUETOOTH) return;
        peers.put(peer.key, peer);
        if (connecting && lanReconnectId != null && lanReconnectId.equals(peer.peerId) && peer.mode == connectingMode) {
            clearReconnectWait(); status = UiText.of("connecting");
            if (expectedAutomaticRoot == null) lan.stopSearch();
            lan.connect(peer.host, peer.port);
        }
        changed();
    }
    public void onLost(String key) { peers.remove(key); changed(); }
    public void onSearching(int mode, boolean searching) { if (mode == Peer.LAN) lanSearching = searching; else if(mode==Peer.BLUETOOTH)bluetoothSearching = searching; changed(); }
    public void onSearchStopFailed(int mode, UiText message) { if(mode==Peer.LAN||mode==Peer.BLUETOOTH)fail(message); }
    public void onListening(int mode, UiText detail) { if (mode == Peer.LAN) { lanInfo = detail; lanListening = true; } else if(mode==Peer.BLUETOOTH){ bluetoothInfo = detail; bluetoothListening = true; } changed(); }
    public void onError(int mode, UiText message, boolean fatal) {
        if(mode!=Peer.LAN&&mode!=Peer.BLUETOOTH)return;
        if (fatal) {
            if(connecting && connectingMode == mode)cancelOutgoing();
            if(mode == Peer.LAN) { lanRunning = false; lanListening = false; lanSearching = false; lanInfo = UiText.of("notStarted"); }
            else { bluetoothRunning = false; bluetoothListening = false; bluetoothSearching = false; bluetoothInfo = UiText.of("notStarted"); }
            peers.entrySet().removeIf(entry -> entry.getValue().mode == mode);
            if (active != null && sessionMode == mode) closeActive(message);
        }
        fail(message);
    }
    public void onConnectFailed(int mode, UiText message) {
        if (!connecting || connectingMode != mode || active != null) return;
        cancelOutgoing(); status = UiText.of("connectionUnavailable"); fail(message);
    }
    public void onConnection(int mode, StreamConnection connection, boolean incoming) { onConnection(mode, connection, incoming, null); }
    public void onConnection(int mode, StreamConnection connection, boolean incoming, String bluetoothAddress) {
        if (incoming && hub == this && active != null && connected && mode == Peer.LAN && messageEventsEnabled) {
            ChatController lane = available(mode);
            if (lane == null) close(connection); else lane.onConnection(mode,connection,true,bluetoothAddress);
            return;
        }
        final boolean yielding = incoming && connecting && connectingMode == mode && expectedAutomaticRoot != null &&
                localId.compareTo(expectedPeerId) > 0;
        ConnectionRole role = yielding ? ConnectionRole.PEER_REQUESTED : ConnectionRole.decide(false,incoming,connecting,connectingMode==mode);
        if (destroyed || identity == null || !running(mode) || active != null || role==ConnectionRole.DISCARD) { close(connection); return; }
        if (!noiseIdentity.isDone()) {
            if (!waitingForNoise.isEmpty()) { close(connection); return; }
            waitingForNoise.add(connection);
            noiseIdentity.whenComplete((key,failure)->main.post(()->{if(waitingForNoise.remove(connection))onConnection(mode,connection,incoming,bluetoothAddress);}));
            return;
        }
        final byte[] staticKey;
        try{staticKey=noiseIdentity.getNow(null);if(staticKey==null)throw new CompletionException(new IOException("Noise identity unavailable"));}
        catch(CompletionException failure){close(connection);cancelOutgoing();fail(UiText.of("identityUnavailableRestart"));return;}
        final boolean userRequested=role.userRequested();
        final String expected = userRequested || yielding ? expectedPeerId : null;
        final long attemptRevision = expected == null ? -1 : trust.peerRevision(expected);
        final String automaticRoot = userRequested || yielding ? expectedAutomaticRoot : null;
        final boolean openChat = userRequested && openOutgoingChat;
        final boolean remember = userRequested && rememberOutgoing;
        final String socketAddress = bluetoothAddress != null ? bluetoothAddress : incoming ? null : outgoingBluetoothAddress;
        if (yielding) {
            // The UUID orders simultaneous calls only. The inbound socket must still prove the exact saved pin.
            cancelOutgoing();
            expectedPeerId = expected;
            expectedAutomaticRoot = automaticRoot;
        }
        clearReconnectWait(); connecting = true; connectingMode = mode; connected = false; connectedPeerId = null;
        sessionMode = mode; remoteHello = null; authorization = null;activeBluetoothAddress=socketAddress;
        status = UiText.of("handshake"); error = UiText.EMPTY;
        final FramedSession[] reference = new FramedSession[1];
        try{reference[0] = FramedSession.secure(connection, localId, nickname, identity,staticKey,!incoming,new FramedSession.Listener() {
            public void onHello(Frame hello) { main.post(() -> {
                if (active != reference[0]) return;
                String publicKey = reference[0].remotePublicKey();
                if (yielding && (!Objects.equals(expected, hello.id) || !Objects.equals(automaticRoot, publicKey))) {
                    closeActive(UiText.of("connectionUnavailable"));
                    return;
                }
                if (publicKey == null || (expected != null && (!expected.equals(hello.id) || attemptRevision != trust.peerRevision(expected)))) {
                    closeActive(UiText.of("identityMismatch")); fail(UiText.of("identityVerificationFailed")); return;
                }
                for (ChatController lane : hub.lanes) {
                    if (lane != ChatController.this && hello.id.equals(lane.connectionPeer())) {
                        closeActive(UiText.of("busy"));
                        return;
                    }
                }
                remoteHello = hello;
                final long revision = trust.peerRevision(hello.id);
                final ChatStore.TrustedDevice[] pin = new ChatStore.TrustedDevice[1];
                db(() -> pin[0] = store.trusted(hello.id), () -> {
                    if (active != reference[0] || revision != trust.peerRevision(hello.id)) return;
                    String savedRoot = pin[0] == null ? null : pin[0].publicKey;
                    if (automaticRoot != null && !automaticRoot.equals(savedRoot)) {
                        closeActive(UiText.of("trustRevokedCanceled"));
                        return;
                    }
                    authorization = trust.begin(hello.id, publicKey, savedRoot, userRequested && automaticRoot == null, remember);
                    if (authorization.decision == TrustPolicy.Decision.IDENTITY_CHANGED) {
                        verifiedRoots.remove(hello.id);db(()->store.clearVerification(hello.id),null);
                        closeActive(UiText.of("identityChangedRejected"));
                        fail(UiText.of("androidIdentityChanged"));
                    } else if (authorization.decision == TrustPolicy.Decision.APPROVE) {
                        if (openChat) openPrivateChat(hello, reference[0]);
                        status = userRequested ? UiText.of("waitingPeerConsent") : UiText.of("completingConnection");
                        approveWithFiles(reference[0]);
                        changed();
                    } else {
                        approvalId = UUID.randomUUID().toString(); approvalName = hello.body; status = UiText.of("consent"); changed();
                    }
                });
            }); }
            public void onReady() { main.post(() -> {
                if (active != reference[0] || remoteHello == null || !reference[0].isReady() || !trust.ready(authorization)) return;
                connected = true; connecting = false; connectedPeerId = remoteHello.id;
                approvalId = null; approvalName = null; expectedPeerId = null; expectedAutomaticRoot = null;
                outgoingBluetoothAddress = null; openOutgoingChat = false;
                Frame hello = remoteHello; TrustPolicy.Authorization grant = authorization;
                FramedSession wire=reference[0];
                if(transfers==null||!transfers.v2()){closeActive(UiText.of("attachmentFailed"));return;}
                if (messageEventsEnabled) main.postDelayed(() -> { if (wire == active) flushOutbox(); }, 800);
                startFileRoutes(wire,grant);
                startAvatars(wire,grant);
                if (userRequested && automaticRoot == null && !openChat) {
                    hub.selectConversation(new ChatStore.Conversation(hello.id, hello.body, 0));
                }
                status = UiText.of("connectedVia", UiText.of(modeKey(mode))); changed();
                db(() -> {
                    trust.persist(grant, () -> store.remember(hello.id, hello.body, grant.publicKey, mode, socketAddress));
                    store.touch(hello.id, hello.body);
                }, ChatController.this::refresh);
            }); }
            public void onAttachment(Frame frame){main.post(()->{if(active==reference[0]&&transfers!=null)transfers.receive(frame);});}
            public void onFileRoute(FileRoutePacket packet){receiveFile(reference[0],packet,null);}
            public void onTransfer(TransferPacket packet){receiveFile(reference[0],null,packet);}
            public void onFileLink(FileLinkPacket packet){receiveFileLink(reference[0],packet);}
            public void onAvatar(AvatarPacket packet){
                if(active!=reference[0]||!reference[0].avatarsSupported())return;
                AvatarSync sync=avatarSync;
                if(sync!=null){if(!sync.receive(packet))reference[0].close(UiText.of("busy"));}
                else if(avatarPreparing||!connected){if(!pendingAvatars.offer(new PendingAvatar(reference[0],packet)))reference[0].close(UiText.of("busy"));}
            }
            public void onText(Frame frame) { main.post(() -> {
                if (active != reference[0] || remoteHello == null || !reference[0].isReady()) return;
                String id = remoteHello.id, name = remoteHello.body;
                String generation = reference[0].connectionGeneration();
                boolean[] inserted = new boolean[1];
                db(() -> inserted[0] = store.save(id, name, frame, false), () -> {
                    reference[0].acknowledge(frame.id);
                    if (inserted[0] && !frame.mutation() && frame.type != Frame.REACTION_V1) {
                        String body = frame.type == Frame.REPLY_V1 ? frame.body.substring(37) : frame.body;
                        hooks.onIncomingMessage(new IncomingMessage(id, name, frame.id, body, false, generation));
                    }
                    refresh();
                });
            }); }
            public void onReadReceiptPolicy(){if(readPolicyNoticeQueued.compareAndSet(false,true))main.post(()->{readPolicyNoticeQueued.set(false);flushReadReceipts();});}
            public void onReadReceipt(ReadReceiptPacket packet){main.post(()->{
                FramedSession wire=reference[0];if(active!=wire||remoteHello==null||!wire.currentReadReceipt(packet))return;
                String peer=remoteHello.id;
                db(()->{if(active==wire&&wire.currentReadReceipt(packet)){if(packet.kind==ReadReceiptPacket.READ)store.read(peer,packet.ids);else store.readAcknowledged(peer,packet.ids);}},()->{
                    if(active!=wire||!wire.currentReadReceipt(packet))return;
                    if(packet.kind==ReadReceiptPacket.READ){wire.acknowledgeReadReceipt(packet);refresh();}else wire.readReceiptPersisted(packet);
                });
            });}
            public void onMessageEvents() { main.post(() -> { flushReaction(); flushOutbox(); changed(); }); }
            public void onTextLimit(int bytes){main.post(()->{if(active==reference[0]) { flushOutbox(); changed(); }});}
            public void onTextWritten(String id) { main.post(()->{
                if(active!=reference[0]||remoteHello==null)return;
                String peerId=remoteHello.id;db(()->store.sent(peerId,id),ChatController.this::refresh);
            }); }
            public void onAck(String id) { main.post(() -> {
                if (active != reference[0] || remoteHello == null) return;
                String peerId = remoteHello.id;
                if (id.equals(pendingReactionId)) {
                    pendingReactionId = null;
                    db(() -> store.acknowledgeReaction(peerId, id), ChatController.this::flushReaction);
                } else if (messageEventsEnabled) {
                    db(() -> store.acknowledge(peerId,id), () -> {
                        if (active == reference[0] && id.equals(inflight)) inflight = null;
                        refresh();
                        flushOutbox();
                    });
                } else db(() -> store.delivered(peerId, id), () -> { refresh(); flushReaction(); });
            }); }
            public void onFailure(IOException failure){AutomaticFileRoutes routes=fileRoutes;if(active==reference[0]&&routes!=null)routes.parentFailure(failure);}
            public void onClosed(UiText reason) { main.post(() -> {
                AutomaticFileRoutes routes=fileRoutes;
                if(active==reference[0]&&routes!=null&&java.util.Set.of("disconnected","sendInterrupted","peerUnresponsive").contains(reason.key)&&routes.parentClosed()){
                    connected=false;status=UiText.of("fileRecoveringLan");cancelOutgoing();changed();
                    routes.parentRecoveryFinished().whenComplete((value,error)->main.post(()->{if(active==reference[0])releaseSession(reference[0],reason);}));return;
                }
                releaseSession(reference[0],reason);
            }); }
        },true,true);}catch(IOException failure){close(connection);cancelOutgoing();status=UiText.of("connectionUnavailable");fail(UiText.of("identityUnavailableRestart"));return;}
        pendingReactionId = null;
        inflight = null;
        attachmentToken++;active = reference[0];
        if (messageEventsEnabled) active.enableMessageEvents();
        active.setReadReceiptsEnabled(readReceiptsEnabled); active.start(); changed();
    }
    public void approve(String token) { approve(token, true); }
    private void startFileRoutes(FramedSession wire,TrustPolicy.Authorization grant) {
        Frame hello=remoteHello;long revision=trust.peerRevision(hello.id);
        filePauseStopped=CompletableFuture.completedFuture(null);
        AutomaticFileRoutes routes=new AutomaticFileRoutes(wire,localId,nickname,identity,noiseIdentity.getNow(null),hello.id,grant.publicKey,transportKey(),
            ()->!destroyed&&active==wire&&authorization==grant&&trust.ready(grant)&&trust.peerRevision(hello.id)==revision,
            new AndroidFilePlatform(applicationContext,localId,nickname,hello.id),new AutomaticFileRoutes.Listener(){
                public void receive(TransferPacket packet){receive(packet,()->true);}
                public void receive(TransferPacket packet,java.util.function.BooleanSupplier current){ClientAttachmentTransfers files=transfers;if(active!=wire||files==null)return;try{files.receive(packet,()->active==wire&&current.getAsBoolean());}catch(IOException failure){if(active==wire&&current.getAsBoolean()){AutomaticFileRoutes routes=fileRoutes;if(routes!=null)routes.abort();}}}
                public void changed(){main.post(()->{if(active==wire&&!destroyed)ChatController.this.changed();});}
                public boolean busy(){ClientAttachmentTransfers files=transfers;return active==wire&&(!selectingSources.isEmpty()||files!=null&&files.routeBusy());}
                public void failed(IOException failure){ClientAttachmentTransfers files=transfers;if(active!=wire||files==null)return;CompletableFuture<Void> stopped=files.pauseOnDisconnect();filePauseStopped=stopped;stopped.whenComplete((value,error)->main.post(()->{if(active==wire&&!destroyed)fail(attachmentError(error==null?failure:error));}));}
            });
        fileRoutes=routes;storage.execute(()->{try{for(ChatStore.Message message:store.messages(hello.id))if(message.attachment!=null)routes.rememberHistory(message.attachment);}catch(RuntimeException ignored){}});if(transfers!=null)routes.attachFiles(transfers);routes.start();drainPendingFiles(wire);
    }
    private void receiveFile(FramedSession wire,FileRoutePacket control,TransferPacket packet){
        if(active!=wire)return;AutomaticFileRoutes routes=fileRoutes;
        if(routes!=null){if(control!=null)routes.receiveControl(control);else routes.receiveChatTransfer(packet);return;}
        if(!pendingFiles.offer(new PendingFile(wire,control,packet,null))){wire.close(UiText.of("busy"));return;}
        main.post(()->drainPendingFiles(wire));
    }
    private void receiveFileLink(FramedSession wire,FileLinkPacket packet){
        if(active!=wire)return;AutomaticFileRoutes routes=fileRoutes;
        if(routes!=null){routes.receiveFileLink(packet);return;}
        if(!pendingFiles.offer(new PendingFile(wire,null,null,packet))){wire.close(UiText.of("busy"));return;}
        main.post(()->drainPendingFiles(wire));
    }
    private void drainPendingFiles(FramedSession wire){
        AutomaticFileRoutes routes=fileRoutes;if(active!=wire||routes==null)return;
        PendingFile pending;while((pending=pendingFiles.poll())!=null)if(pending.wire()==wire){if(pending.control()!=null)routes.receiveControl(pending.control());else if(pending.link()!=null)routes.receiveFileLink(pending.link());else routes.receiveChatTransfer(pending.transfer());}
    }
    private AttachmentRecord decorateFileRoute(AttachmentRecord record)throws IOException {
        AutomaticFileRoutes routes=fileRoutes;return routes==null?record:routes.decorate(record);
    }
    private CompletableFuture<AutomaticFileRoutes.Route> fileReady(ClientAttachmentTransfers expected,long token) {
        return fileReady(expected,token,false);
    }
    private CompletableFuture<AutomaticFileRoutes.Route> fileReady(ClientAttachmentTransfers expected,long token,boolean newBatch) {
        AutomaticFileRoutes routes=fileRoutes;
        if(routes==null||expected!=transfers||token!=attachmentToken)return failedAttachmentFuture(new LocalizedIOException(UiText.of("notConnected")));
        return filePauseStopped.thenCompose(value->newBatch?routes.prepareNewBatch():routes.ensureReady()).thenApply(route->{
            if(destroyed||routes!=fileRoutes||expected!=transfers||token!=attachmentToken)throw new CompletionException(new LocalizedIOException(UiText.of("notConnected")));
            return route;
        });
    }
    private void startAvatars(FramedSession wire,TrustPolicy.Authorization grant) {
        if(!wire.avatarsSupported()||grant==null||identity==null||identity.publicKey().equals(grant.publicKey)){pendingAvatars.clear();return;}
        avatarPreparing=true;
        CompletableFuture<AvatarSync> preparing=new CompletableFuture<>();
        try{storage.execute(()->{
            try {
                Path directory=applicationContext.getFilesDir().getCanonicalFile().toPath().resolve("avatars");
                AvatarSync sync=new AvatarSync(new AvatarStore(directory,identity.publicKey()),new AvatarStore(directory,grant.publicKey),wire::sendAvatar,new AvatarSync.Listener(){
                    public void onChanged(AvatarSnapshot snapshot){main.post(()->{if(!destroyed&&active==wire&&authorization==grant&&trust.ready(grant))AndroidAvatars.get(applicationContext).refresh(grant.publicKey);});}
                    public void onProtocolError(IOException error){if(active==wire)wire.close(UiText.of("disconnected"));}
                });
                preparing.complete(sync);
            }catch(Exception failure){preparing.completeExceptionally(failure);}
        });}catch(RejectedExecutionException stopped){preparing.completeExceptionally(stopped);}
        preparing.whenComplete((sync,error)->main.post(()->{
            if(destroyed||active!=wire||authorization!=grant||!wire.isReady()||!trust.ready(grant)){if(sync!=null)sync.close();return;}
            avatarPreparing=false;
            if(error!=null){pendingAvatars.clear();fail(UiText.of("avatarSaveFailed"));return;}
            avatarSync=sync;sync.start();PendingAvatar pending;while((pending=pendingAvatars.poll())!=null)if(pending.wire()==wire&&!sync.receive(pending.packet())){wire.close(UiText.of("busy"));break;}
        }));
    }
    public void approve(String token, boolean remember) { approve(token, remember, false); }
    public void acceptPrivateRequest(String token, boolean remember) { approve(token, remember, true); }
    private void approve(String token, boolean remember, boolean openChat) {
        if (hub == this && approvalSession() != this) { approvalSession().approve(token,remember,openChat); return; }
        if (active == null || approvalId == null || !Objects.equals(token, approvalId) || remoteHello == null) return;
        if (!trust.approve(authorization, remember)) return;
        approvalId = null; approvalName = null; status = UiText.of("waitingBothReady");
        if (openChat) openPrivateChat(remoteHello, active);
        approveWithFiles(active); changed();
    }
    /** Prepare the file reader before READY can allow the peer to send DATA. */
    private void approveWithFiles(FramedSession wire) {
        if(active!=wire||remoteHello==null||attachmentsPreparing!=null)return;
        Frame hello=remoteHello;TrustPolicy.Authorization grant=authorization;long revision=trust.peerRevision(hello.id);boolean rfcomm=sessionMode==Peer.BLUETOOTH;
        CompletableFuture<Void> previousStopped=attachmentsStopped.handle((value,failure)->null);
        CompletableFuture<ClientAttachmentTransfers> preparing=new CompletableFuture<>();attachmentsPreparing=preparing;
        previousStopped.whenComplete((ignored,stopFailure)->{
            if(stopFailure!=null){preparing.completeExceptionally(stopFailure);return;}
            try{fileSelection.execute(()->{
                try {
                    if(active!=wire||destroyed)throw new IOException("Session changed during preparation");
                    Path directory=store.attachmentDirectory(hello.id);String localRoot=identity.fingerprint(),remoteRoot=DeviceIdentity.fingerprint(wire.remotePublicKey());
                    AttachmentTransferV2.SourceResolver sources=checkpoint->{String saved=checkpoint.sourceReference();
                        if(saved.startsWith("snapshot:\n"))return OwnedSnapshotSource.restore(directory.resolve(".sources-v2"),saved,checkpoint.key().sourceGeneration());
                        AndroidAttachmentSource source=new AndroidAttachmentSource(applicationContext,Uri.parse(saved.split("\n",2)[0]),checkpoint.key().sourceGeneration());
                        if(!saved.equals(source.persistentReference())){source.close();source.discard();throw new LocalizedIOException(UiText.of("attachmentSourceChanged"));}return source;};
                    AttachmentTransferV2 engine=new AttachmentTransferV2(directory,localRoot,remoteRoot,wire.connectionGeneration(),rfcomm,new AttachmentTransferV2.Wire(){
                        public boolean send(TransferPacket packet){AutomaticFileRoutes routes=fileRoutes;return active==wire&&routes!=null&&routes.send(packet);}public void abort(){AutomaticFileRoutes routes=fileRoutes;if(active==wire&&routes!=null)routes.abort();}
                        public boolean recoverableDisconnect(){return true;}
                        public boolean highBandwidth(){AutomaticFileRoutes routes=fileRoutes;return active==wire&&routes!=null&&routes.highBandwidth();}
                        public boolean restoreOffer(TransferPacket packet){AutomaticFileRoutes routes=fileRoutes;return active==wire&&routes!=null&&routes.sendRecoveryOffer(packet);}
                    },new AttachmentTransferV2.Listener(){
                        public void changed(AttachmentRecord original)throws IOException {
                            AttachmentRecord record=decorateFileRoute(original);
                            boolean newlyReceived;
                            try{newlyReceived=storage.submit(()->store.attachment(hello.id,hello.body,record)).get(10,TimeUnit.SECONDS);}
                            catch(Exception failure){throw new IOException("Attachment metadata save failed",failure);}
                            if(!record.outgoing&&record.state.equals("received")&&record.info.mime.startsWith("image/"))try{GalleryPublisher.get(applicationContext).export(hello.id,record,AttachmentTransfer.file(directory,record.info,false),false);}catch(IOException exportFailure){main.post(()->{if(!destroyed)fail(UiText.of("gallerySaveFailed"));});}
                            if(!record.outgoing&&record.state.equals("received"))try{AttachmentLocations.get(applicationContext).saveReceived(hello.id,record,false);}catch(IOException exportFailure){main.post(()->{if(!destroyed)fail(UiText.of("receiveFolderFailed"));});}
                            main.post(()->{
                                if(destroyed)return;
                                if(newlyReceived)hooks.onIncomingMessage(new IncomingMessage(hello.id, hello.body, record.info.id,
                                        record.info.name, true, wire.connectionGeneration()));
                                AttachmentProgress previous = transferProgress.get(progressKey(hello.id, record));
                                // Byte checkpoints update history on disk; only phase and route changes reload the list.
                                if (!scopedAttachmentProgress || newlyReceived || previous == null
                                        || previous.record().info != record.info
                                        || !previous.record().state.equals(record.state)
                                        || !previous.record().route.equals(record.route)) refresh();
                            });
                        }
                        public void progress(AttachmentRecord original, TransferProgress progress) {
                            if (active != wire) return;
                            AttachmentRecord record;
                            try { record = decorateFileRoute(original); } catch (IOException invalid) { return; }
                            main.post(() -> {
                                if (!destroyed && active == wire) publishAttachmentProgress(hello.id, record, progress);
                            });
                        }
                    },attachmentStorage);
                    ClientAttachmentTransfers files=new ClientAttachmentTransfers(directory,engine,sources,selected->{
                        if(selected.reference().startsWith("snapshot:\n"))return OwnedSnapshotSource.restore(directory.resolve(".sources-v2"),selected.reference(),selected.generation());
                        AndroidAttachmentSource source=new AndroidAttachmentSource(applicationContext,Uri.parse(selected.reference().split("\n",2)[0]),selected.generation());
                        if(selected.exact()&&!selected.reference().equals(source.persistentReference())){source.close();throw new LocalizedIOException(UiText.of("attachmentSourceChanged"));}return source;
                    });
                    files.batchListener(new AttachmentBatchQueue.Listener(){
                        public void changed(AttachmentRecord original)throws IOException {AttachmentRecord record=decorateFileRoute(original);try{storage.submit(()->store.attachment(hello.id,hello.body,record)).get(10,TimeUnit.SECONDS);}catch(Exception failure){throw new IOException("Batch history save failed",failure);}main.post(()->{if(!destroyed)refresh();});releaseUnusedSources();}
                        public void finished(AttachmentRecord record){releaseUnusedSources();}
                        private void releaseUnusedSources(){try{fileSelection.execute(()->{try{AndroidAttachmentSource.releaseUnusedGrants(applicationContext);}catch(IOException ignored){}});}catch(RejectedExecutionException stopped){}}
                    });
                    preparing.complete(files);
                }catch(Exception failure){preparing.completeExceptionally(failure);}
            });}catch(RejectedExecutionException failure){preparing.completeExceptionally(failure);}
        });
        preparing.whenComplete((prepared,failure)->main.post(()->{
            if(active!=wire||destroyed||authorization!=grant||trust.peerRevision(hello.id)!=revision){if(prepared!=null)prepared.shutdown();return;}
            if(failure!=null){closeActive(UiText.of("attachmentFailed"));fail(attachmentError(failure));return;}
            transfers=prepared;wire.approve();changed();
        }));
    }
    public void reject(String token) {
        if (hub == this && approvalSession() != this) { approvalSession().reject(token); return; }
        FramedSession wire = active;
        if (wire == null || approvalId == null || !Objects.equals(token, approvalId)) return;
        UiText reason = UiText.of("connectionRejected");
        releaseSession(wire, reason);
        wire.finish(reason);
    }
    private void openPrivateChat(Frame hello, FramedSession wire) {
        openedPrivateGeneration = wire.connectionGeneration();
        hub.openedPrivateChat = UUID.randomUUID().toString();
        hub.selectConversation(new ChatStore.Conversation(hello.id, hello.body, 0));
    }
    private void releaseSession(FramedSession session, UiText reason) {
        if (active != session) return;
        String peerId = remoteHello == null ? null : remoteHello.id;
        if(fileRoutes!=null){fileRoutes.close();fileRoutes=null;}pendingFiles.clear();
        if(avatarSync!=null){avatarSync.close();avatarSync=null;}avatarPreparing=false;pendingAvatars.clear();
        if(transfers!=null){recordAttachmentShutdown(transfers.shutdown());transfers=null;}attachmentToken++;
        if(attachmentsPreparing!=null){CompletableFuture<ClientAttachmentTransfers> pending=attachmentsPreparing;attachmentsPreparing=null;
            recordAttachmentShutdown(pending.handle((created,failure)->created==null?CompletableFuture.<Void>completedFuture(null):created.shutdown()).thenCompose(value->value));}
        selectingSources.forEach((source,token)->{if(token!=attachmentToken){selectingSources.remove(source);try{source.close();}catch(IOException ignored){}}});
        trust.cancel(authorization); authorization = null; active = null; remoteHello = null;
        transferProgress.clear();
        for (Set<Consumer<AttachmentProgress>> observers : List.copyOf(progressObservers.values())) {
            for (Consumer<AttachmentProgress> observer : List.copyOf(observers)) observer.accept(null);
        }
        connected = false; connectedPeerId = null; approvalId = null; approvalName = null;
        cancelOutgoing(); status = reason;
        if (peerId != null) db(() -> store.uncertain(peerId), this::refresh);
        changed();
    }
    private void closeActive(UiText reason) {
        FramedSession session = active;
        if (session != null) { releaseSession(session, reason); session.close(reason); }
    }
    private static void close(StreamConnection connection) { try { connection.close(); } catch (IOException ignored) {} }
    public void disconnect() { closeActive(UiText.of("connectionEnded")); cancelOutgoing(); status = UiText.of("connectionEnded"); changed(); }
    public void disconnectPrivately() {
        UiText reason = UiText.of("connectionEnded");
        FramedSession wire = active;
        if (wire != null) { releaseSession(wire, reason); wire.finish(reason); }
        else { cancelOutgoing(); status = reason; changed(); }
    }
    public boolean canSend() { return !savingMessage && connected && active != null && active.isReady() && remoteHello != null && Objects.equals(selectedId, connectedPeerId); }
    public int textLimit(){return active==null?TextLimits.LEGACY_BYTES:active.textLimit();}
    public long attachmentSessionToken(){return attachmentToken;}
    public String transferDiagnostics(){
        FramedSession wire=active;ClientAttachmentTransfers files=transfers;
        return "diagnostics_schema=1\nendpoint=android\nversion="+LanguageRegistry.VERSION+"\ntransport="+transportKey()+"\n"+lan.diagnostics()+(fileRoutes==null?"":fileRoutes.diagnostics())+(wire==null?"active_session=false\n":wire.diagnostics())+(files==null?"":files.diagnostics());
    }
    public boolean canSendAttachment(){return canSend()&&transfers!=null&&active.attachmentsSupported();}
    public long attachmentRetryRevision(){return attachmentRetryRevision;}
    /** Saved picker state includes both proven roots and the Noise connection generation. */
    public String attachmentSelectionSession(String peer){
        FramedSession wire=active;TrustPolicy.Authorization grant=authorization;
        if(!connected||!Objects.equals(peer,selectedId)||!Objects.equals(peer,connectedPeerId)||wire==null||!wire.isReady()||transfers==null||!wire.attachmentsSupported()||!wire.endToEndEncrypted()||!trust.canVerify(grant)||identity==null)return null;
        return identity.publicKey()+"\n"+grant.publicKey+"\n"+wire.connectionGeneration();
    }
    public AttachmentBatchQueue.RetryState attachmentRetryState(String peer,String id){
        if(retryingAttachments.containsKey(peer+":"+attachmentToken+":"+id))return AttachmentBatchQueue.RetryState.RETRYING;
        ClientAttachmentTransfers files=transfers;return files!=null&&Objects.equals(peer,connectedPeerId)?files.retryState(id):AttachmentBatchQueue.RetryState.AVAILABLE;
    }
    public boolean hasRetryableAttachmentBatch(String peer,String id){ClientAttachmentTransfers files=transfers;return files!=null&&Objects.equals(peer,connectedPeerId)&&files.hasRetryableBatch(id);}
    private static String progressKey(String peer, AttachmentRecord record) {
        return peer + ":" + record.info.id + ":" + record.outgoing;
    }

    public TransferProgress transferProgress(String peer, AttachmentRecord record) {
        AttachmentProgress value = transferProgress.get(progressKey(peer, record));
        return value == null ? TransferProgress.UNKNOWN : value.measurement();
    }

    public void useScopedAttachmentProgress() { scopedAttachmentProgress = true; }

    public AutoCloseable observeAttachmentProgress(String peer, AttachmentRecord record, Consumer<AttachmentProgress> observer) {
        String key = progressKey(peer, record);
        Set<Consumer<AttachmentProgress>> observers = progressObservers.computeIfAbsent(key, unused -> new HashSet<>());
        observers.add(observer);
        observer.accept(transferProgress.get(key));
        return () -> {
            observers.remove(observer);
            if (observers.isEmpty()) progressObservers.remove(key, observers);
        };
    }

    private void publishAttachmentProgress(String peer, AttachmentRecord record, TransferProgress measurement) {
        String key = progressKey(peer, record);
        if (!record.active() && !record.resumable()) {
            transferProgress.remove(key);
            // The persisted terminal record will replace the row.
            return;
        }
        AttachmentProgress sample = new AttachmentProgress(record, measurement);
        transferProgress.put(key, sample);
        if (scopedAttachmentProgress) {
            Set<Consumer<AttachmentProgress>> observers = progressObservers.get(key);
            if (observers != null) for (Consumer<AttachmentProgress> observer : List.copyOf(observers)) observer.accept(sample);
        } else {
            if (Objects.equals(selectedId, peer)) messages = liveMessages(messages, peer);
            changed();
        }
    }
    public TransferPath attachmentRoute(String peer,AttachmentRecord record) {
        if(record==null)return TransferPath.NONE;
        FramedSession wire=active;
        boolean ready=connected&&Objects.equals(peer,connectedPeerId)&&wire!=null&&wire.isReady()&&wire.attachmentsSupported();
        AutomaticFileRoutes routes=fileRoutes;
        if (routes != null && Objects.equals(peer, connectedPeerId) && (record.active() || record.resumable())) {
            TransferPath activity = routes.activityPath();
            if (activity != null) return activity;
        }
        if(ready&&routes!=null&&record.outgoing&&record.route.isEmpty()&&(record.state.equals("queued")||record.state.equals("preparing")))return routes.pendingPath();
        return TransferPath.forAttachment(record.route,ready,record);
    }
    public boolean endToEndEncrypted(String peer){FramedSession wire=active;return connected&&Objects.equals(peer,connectedPeerId)&&wire!=null&&wire.endToEndEncrypted();}
    public boolean identityVerified(String peer){return endToEndEncrypted(peer)&&authorization!=null&&authorization.publicKey.equals(verifiedRoots.get(peer));}
    public IdentityVerification verification(String peer){
        if(!endToEndEncrypted(peer)||!trust.canVerify(authorization))return null;
        try{return new IdentityVerification(peer,identity.publicKey(),authorization.publicKey,active.connectionGeneration(),identityVerified(peer));}
        catch(GeneralSecurityException invalid){fail(UiText.of("identityVerificationFailed"));return null;}
    }
    public boolean verificationCurrent(IdentityVerification expected){
        return expected!=null&&endToEndEncrypted(expected.peerId)&&trust.canVerify(authorization)&&expected.localRoot.equals(identity.publicKey())&&expected.remoteRoot.equals(authorization.publicKey)&&expected.generation.equals(active.connectionGeneration());
    }
    public void verifyIdentity(IdentityVerification expected,String scanned,java.util.function.Consumer<Boolean> completion){
        if(!verificationCurrent(expected)||scanned!=null&&!expected.code.matchesQr(scanned)){completion.accept(false);return;}
        FramedSession wire=active;TrustPolicy.Authorization grant=authorization;String name=remoteHello.body,address=activeBluetoothAddress;int mode=sessionMode;
        storage.execute(()->{
            boolean saved=false;UiText failure=null;
            try{saved=trust.verify(grant,()->{
                if(active!=wire||!wire.endToEndEncrypted())throw new CancellationException("Verification session closed");
                store.remember(expected.peerId,name,expected.remoteRoot,mode,address);store.markVerified(expected.peerId,expected.localRoot,expected.remoteRoot);
            });}
            catch(CancellationException canceled){}catch(RuntimeException error){failure=UiText.of("storageFailure");}
            boolean result=saved;UiText problem=failure;main.post(()->{
                if(destroyed)return;boolean current=result&&verificationCurrent(expected);if(current)verifiedRoots.put(expected.peerId,expected.remoteRoot);
                if(problem!=null)fail(problem);completion.accept(current);changed();refresh();
            });
        });
    }
    private List<ChatStore.Message> liveMessages(List<ChatStore.Message> history,String peer){
        List<ChatStore.Message> values=new ArrayList<>(history.size());
        for(ChatStore.Message message:history){AttachmentRecord previous=message.attachment;AttachmentProgress value=previous==null?null:transferProgress.get(progressKey(peer, previous));
            if(value!=null&&previous.mayReplace(value.record())){AttachmentRecord record=value.record();
                if(record.route.isEmpty()&&!previous.route.isEmpty())try{record=record.withRoute(previous.route);}catch(IOException invalid){values.add(message);continue;}
                String state = !record.outgoing || "read".equals(message.state) ? message.state
                        : record.state.equals("delivered") ? ChatStore.DELIVERED : record.active() ? ChatStore.PENDING : ChatStore.UNKNOWN;
                values.add(new ChatStore.Message(message.id,message.text,state,message.outgoing,message.time,record));
            }else values.add(message);
        }return values;
    }
    public long attachmentQuota(){return attachmentStorage==null?TransferStorageBudget.DEFAULT_QUOTA:attachmentStorage.quota();}
    public boolean anyActiveAttachments() {
        for (ChatController lane : lanes) if (lane.hasActiveAttachments()) return true;
        return false;
    }
    public void controlAllAttachments(boolean pause) {
        for (ChatController lane : lanes) if (lane.hasActiveAttachments()) {
            if (pause) lane.pauseAttachments(); else lane.cancelAttachments();
        }
    }
    public boolean hasActiveAttachments(){return !selectingSources.isEmpty()||transfers!=null&&transfers.hasActive();}
    public boolean isPreparingAttachment(){return !selectingSources.isEmpty();}
    private void recordAttachmentShutdown(CompletableFuture<Void> stopped){
        // Completion is the writer-resource barrier; persistence errors remain reported separately.
        CompletableFuture<Void> reported=stopped.handle((value,failure)->{if(failure!=null)main.post(()->{if(!destroyed)fail(attachmentError(failure));});return null;});
        attachmentsStopped=CompletableFuture.allOf(attachmentsStopped.handle((value,failure)->null),reported);
    }
    public void pauseAttachments(){ClientAttachmentTransfers selected=transfers;if(selected!=null)selected.pauseAll().whenComplete((value,error)->{if(error!=null)main.post(()->fail(attachmentError(error)));});}
    public void cancelAttachments(){attachmentToken++;selectingSources.forEach((source,token)->{selectingSources.remove(source);try{source.close();}catch(IOException ignored){}discardSelection(source);});ClientAttachmentTransfers selected=transfers;if(selected!=null)selected.cancelAll().whenComplete((value,error)->{if(error!=null)main.post(()->fail(attachmentError(error)));});changed();}
    public CompletableFuture<Void> attachmentQuota(long bytes){CompletableFuture<Void> future=new CompletableFuture<>();try{fileSelection.execute(()->{try{if(attachmentStorage==null)attachmentStorage=new TransferStorageBudget(store.attachmentsRoot(),bytes);else attachmentStorage.quota(bytes);preferences.edit().putLong("attachmentQuota",bytes).apply();future.complete(null);}catch(IOException error){future.completeExceptionally(new LocalizedIOException(UiText.of("attachmentQuotaInUse"),error));}});}catch(RejectedExecutionException error){future.completeExceptionally(error);}return future;}
    public void pauseSendQueue(){ClientAttachmentTransfers selected=transfers;if(selected!=null)selected.pauseBatch().whenComplete((value,error)->{if(error!=null)main.post(()->fail(attachmentError(error)));});}
    public void cancelSendQueue(){attachmentToken++;ClientAttachmentTransfers selected=transfers;if(selected!=null)selected.cancelBatch().whenComplete((value,error)->{if(error!=null)main.post(()->fail(attachmentError(error)));});changed();}
    public void resumeAttachments(){ClientAttachmentTransfers selected=transfers;if(selected!=null)fileReady(selected,attachmentToken).thenCompose(route->selected.resumeBatch()).whenComplete((value,error)->{if(error!=null)main.post(()->fail(attachmentError(error)));});}
    // Transfer a locally recorded clip or user-approved archive through the same persistent batch queue.
    public void sendGenerated(String peer,long token,String identity,File file,String name,String mime) {
        ClientAttachmentTransfers selected = transfers;
        if (!canSendAttachment() || token != attachmentToken || !Objects.equals(peer,connectedPeerId)
                || identity == null || !identity.equals(attachmentSelectionSession(peer))) {
            file.delete(); fail(UiText.of("notConnected")); return;
        }
        try {
            fileSelection.execute(() -> {
                Path snapshot = null;
                try {
                    if (!file.getCanonicalFile().getParentFile().equals(applicationContext.getCacheDir().getCanonicalFile())
                            || !file.getName().startsWith("outgoing-")) throw new IOException("Invalid generated source");
                    attachmentStorage.snapshotAllowance(file.length());
                    Path dir = Files.createDirectories(store.attachmentDirectory(peer).resolve(".sources-v2"));
                    snapshot = Files.move(file.toPath(),dir.resolve("source-"+UUID.randomUUID()+".snapshot"),StandardCopyOption.ATOMIC_MOVE);
                    AttachmentBatchQueue.Selection item;
                    try (OwnedSnapshotSource source = new OwnedSnapshotSource(new FileAttachmentSource(snapshot),dir)) {
                        item = new AttachmentBatchQueue.Selection(source.persistentReference(),source.generation(),name,mime,source.size(),true);
                    }
                    main.post(() -> {
                        if (destroyed || selected != transfers || !canSendAttachment() || token != attachmentToken ||
                                !identity.equals(attachmentSelectionSession(peer))) {
                            discardGenerated(dir,item);
                            if (!destroyed) fail(UiText.of("notConnected"));
                            return;
                        }
                        selected.enqueue(List.of(item),fileReady(selected,token,true)).whenComplete((batch,error) -> {
                            if (error != null) {
                                discardGenerated(dir,item);
                                main.post(() -> { if (!destroyed) fail(attachmentError(error)); });
                            }
                        });
                    });
                } catch (Exception error) {
                    if (snapshot != null) try { Files.deleteIfExists(snapshot); } catch (IOException ignored) {}
                    main.post(() -> { if (!destroyed) fail(attachmentError(error)); });
                } finally { file.delete(); }
            });
        } catch (RejectedExecutionException error) { file.delete(); fail(UiText.of("attachmentFailed")); }
    }

    private void discardGenerated(Path dir, AttachmentBatchQueue.Selection item) {
        try { OwnedSnapshotSource.discardSaved(dir,item.reference()); } catch (IOException ignored) {}
    }

    public void sendAttachments(String peer,long token,List<Uri> selectedUris){
        List<Uri> uris=List.copyOf(selectedUris);if(uris.isEmpty()||uris.size()>AttachmentBatchQueue.MAX_PENDING){fail(UiText.of("attachmentBatchLimit",AttachmentBatchQueue.MAX_PENDING));return;}
        if(!canSendAttachment()||token!=attachmentToken||!Objects.equals(peer,connectedPeerId)){fail(UiText.of("notConnected"));return;}ClientAttachmentTransfers selected=transfers;
        AndroidAttachmentSource.retainSelections(uris);
        try{fileSelection.execute(()->{try{
            List<AttachmentBatchQueue.Selection> descriptions=new ArrayList<>();
            for(Uri uri:uris){if(destroyed||token!=attachmentToken)throw new IOException("Attachment session changed");
                try(AndroidAttachmentSource source=new AndroidAttachmentSource(applicationContext,uri)){
                    // A provider can materialize the same document in a new inode on every open.
                    // Queue the URI and metadata; pin the live descriptor when this item's turn starts.
                    // Offered tasks still persist the full source reference for change/resume checks.
                    descriptions.add(new AttachmentBatchQueue.Selection(uri.toString(),source.generation(),source.name(),source.mime(),source.size(),false));
                }
                catch(IOException unavailable){descriptions.add(new AttachmentBatchQueue.Selection(uri.toString(),UUID.randomUUID().toString(),"attachment","application/octet-stream",-1,false));}
            }
            main.post(()->{if(destroyed||selected!=transfers||!canSendAttachment()||token!=attachmentToken||!Objects.equals(peer,connectedPeerId)){releaseSelections(uris);if(!destroyed)fail(UiText.of("notConnected"));return;}
                CompletableFuture<AutomaticFileRoutes.Route> routeReady=fileReady(selected,token,true);
                selected.enqueue(descriptions,routeReady).whenComplete((batch,error)->{releaseSelections(uris);if(error!=null)main.post(()->{if(!destroyed)fail(attachmentError(error));});});
                routeReady.whenComplete((route,error)->{if(error!=null)main.post(()->{if(!destroyed&&selected==transfers&&token==attachmentToken)fail(attachmentError(error));});});
            });
        }catch(Exception failure){releaseSelections(uris);main.post(()->{if(!destroyed)fail(attachmentError(failure));});}});}catch(RejectedExecutionException full){releaseSelections(uris);fail(UiText.of("attachmentFailed"));}
    }
    private void releaseSelections(List<Uri> uris){AndroidAttachmentSource.releaseSelections(uris);try{fileSelection.execute(()->{try{AndroidAttachmentSource.releaseUnusedGrants(applicationContext);}catch(IOException ignored){}});}catch(RejectedExecutionException stopped){}}
    public void sendAttachment(String peer,long token,Uri uri){
        ClientAttachmentTransfers files=transfers;if(files!=null&&files.v2()){sendAttachments(peer,token,List.of(uri));return;}
        if(!canSendAttachment()||token!=attachmentToken||!Objects.equals(peer,connectedPeerId)){fail(UiText.of("notConnected"));return;}
        ClientAttachmentTransfers selected=transfers;
        try{fileSelection.execute(()->{
            AndroidAttachmentSource original=null;
            try{
                original=new AndroidAttachmentSource(applicationContext,uri);
                selectingSources.put(original,token);
                main.post(this::changed);
                String fileName=original.name(),contentType=original.mime();
                AttachmentSource source=selected.prepareSource(original);
                selectingSources.remove(original);selectingSources.put(source,token);
                main.post(()->{
                    selectingSources.remove(source);
                    if(destroyed||!canSendAttachment()||token!=attachmentToken||!Objects.equals(peer,connectedPeerId)){try{source.close();}catch(IOException ignored){}discardSelection(source);if(!destroyed&&token==attachmentToken)fail(UiText.of("notConnected"));return;}
                    changed();fileReady(selected,token,true).whenComplete((route,error)->{
                        if(error!=null){try{source.close();}catch(IOException ignored){}discardSelection(source);main.post(()->{if(!destroyed&&token==attachmentToken)fail(attachmentError(error));});return;}
                        selected.offer(source,fileName,contentType).whenComplete((id,e)->{if(e!=null)main.post(()->{if(!destroyed&&token==attachmentToken)fail(attachmentError(e));});});
                    });
                });
            }catch(Exception e){if(original!=null){selectingSources.remove(original);try{original.discard();}catch(IOException ignored){}}main.post(()->{changed();if(!destroyed&&token==attachmentToken)fail(attachmentError(e));});}
        });}catch(RejectedExecutionException e){fail(UiText.of("attachmentFailed"));}
    }
    private void discardSelection(AttachmentSource source){try{fileSelection.execute(()->{try{source.discard();}catch(IOException ignored){}});}catch(RejectedExecutionException stopped){}}
    private record AttachmentRetrySession(String peer,long token,String identity,ClientAttachmentTransfers files,FramedSession wire,TrustPolicy.Authorization grant){}
    private AttachmentRetrySession attachmentRetrySession(String peer,long token,String expectedIdentity){
        String current=attachmentSelectionSession(peer);
        if(current==null||token!=attachmentToken||expectedIdentity!=null&&!expectedIdentity.equals(current))return null;
        return new AttachmentRetrySession(peer,token,current,transfers,active,authorization);
    }
    private boolean attachmentRetryCurrent(AttachmentRetrySession session){return !destroyed&&session.files()==transfers&&session.wire()==active&&session.grant()==authorization&&session.token()==attachmentToken&&session.identity().equals(attachmentSelectionSession(session.peer()));}
    private void requireFailedAttachment(String peer,String id){
        try(Cursor cursor=store.getReadableDatabase().query("messages",new String[]{"attachment"},"peer_id=? AND id=? AND outgoing=1",new String[]{peer,id},null,null,null,"1")){
            if(!cursor.moveToFirst()||cursor.isNull(0))throw new IOException("Missing failed attachment history");
            AttachmentRecord record=AttachmentRecord.decode(cursor.getString(0));
            if(!record.outgoing||record.info.version!=2||!record.info.id.equals(id)||!record.state.equals("failed"))throw new IOException("Attachment is not an outgoing failed task");
        }catch(IOException invalid){throw new CompletionException(invalid);}
    }
    private <T> CompletableFuture<T> rejectedAttachmentRetry(UiText message){fail(message);CompletableFuture<T> failed=new CompletableFuture<>();failed.completeExceptionally(new LocalizedIOException(message));return failed;}
    @FunctionalInterface private interface AttachmentRetryOperation<T>{CompletableFuture<T> run()throws IOException;}
    @SuppressWarnings("unchecked")
    private <T> CompletableFuture<T> queueAttachmentRetry(AttachmentRetrySession session,String request,List<String> ids,AttachmentRetryOperation<T> operation){
        CompletableFuture<?> previous=attachmentRetryRequests.get(request);if(previous!=null)return (CompletableFuture<T>)previous;
        CompletableFuture<T> result=new CompletableFuture<>();attachmentRetryRequests.put(request,result);
        for(String id:ids)retryingAttachments.merge(session.peer()+":"+session.token()+":"+id,1,Integer::sum);
        attachmentRetryRevision++;error=UiText.EMPTY;changed();
        CompletableFuture<T> admitted;
        try{admitted=CompletableFuture.runAsync(()->{for(String id:ids)requireFailedAttachment(session.peer(),id);},storage).thenCompose(value->fileReady(session.files(),session.token())).thenComposeAsync(value->{
            if(!attachmentRetryCurrent(session))throw new CompletionException(new LocalizedIOException(UiText.of("notConnected")));
            try{return operation.run();}catch(IOException failure){throw new CompletionException(failure);}
        },fileSelection);}catch(RejectedExecutionException stopped){admitted=new CompletableFuture<>();admitted.completeExceptionally(stopped);}
        admitted.whenComplete((value,failure)->main.post(()->{
            attachmentRetryRequests.remove(request,result);
            for(String id:ids){String key=session.peer()+":"+session.token()+":"+id;retryingAttachments.computeIfPresent(key,(ignored,count)->count==1?null:count-1);}
            attachmentRetryRevision++;
            if(attachmentRetryCurrent(session)&&failure!=null)error=attachmentError(failure);
            changed();if(!attachmentRetryCurrent(session))result.completeExceptionally(new LocalizedIOException(UiText.of("notConnected")));else if(failure==null)result.complete(value);else result.completeExceptionally(failure);
        }));return result;
    }
    public CompletableFuture<String> retryAttachment(String peer,long token,String id){
        AttachmentRetrySession session=attachmentRetrySession(peer,token,null);if(session==null)return rejectedAttachmentRetry(UiText.of("notConnected"));
        return queueAttachmentRetry(session,"single:"+peer+":"+token+":"+id,List.of(id),()->session.files().retry(id,()->attachmentRetryCurrent(session)));
    }
    public CompletableFuture<AttachmentBatchQueue.RetryBatchResult> retryFailedAttachmentBatch(String peer,long token,String id){
        AttachmentRetrySession session=attachmentRetrySession(peer,token,null);if(session==null)return rejectedAttachmentRetry(UiText.of("notConnected"));
        List<AttachmentBatchQueue.Item> items=session.files().batchItems();String batch=items.stream().filter(item->item.info().id.equals(id)).map(AttachmentBatchQueue.Item::batchId).findFirst().orElse(null);
        if(batch==null)return rejectedAttachmentRetry(UiText.of("attachmentRetrySelectAgain"));
        List<String> ids=new ArrayList<>();ids.add(id);for(AttachmentBatchQueue.Item item:items)if(item.batchId().equals(batch)&&item.state().equals("failed")&&!item.info().id.equals(id)&&session.files().retryState(item.info().id)!=AttachmentBatchQueue.RetryState.RETRIED)ids.add(item.info().id);
        return queueAttachmentRetry(session,"batch:"+peer+":"+token+":"+batch,ids,()->session.files().retryFailedBatch(id,()->attachmentRetryCurrent(session)));
    }
    public static UiText attachmentRetryBatchFeedback(AttachmentBatchQueue.RetryBatchResult result){
        if(!result.unavailableIds().isEmpty())return UiText.of("attachmentRetryPartial",result.queuedIds().size(),result.unavailableIds().size());
        return UiText.of(result.queuedIds().isEmpty()?"attachmentRetryNone":"attachmentRetryQueued");
    }
    public CompletableFuture<String> retryAttachmentWithSelection(String peer,long token,String expectedSession,String id,Uri uri){
        AttachmentRetrySession session=expectedSession==null?null:attachmentRetrySession(peer,token,expectedSession);if(session==null)return rejectedAttachmentRetry(UiText.of("notConnected"));
        String request="single:"+peer+":"+token+":"+id;CompletableFuture<?> previous=attachmentRetryRequests.get(request);if(previous!=null){@SuppressWarnings("unchecked") CompletableFuture<String> existing=(CompletableFuture<String>)previous;return existing;}
        List<Uri> uris=List.of(uri);AndroidAttachmentSource.retainSelections(uris);
        CompletableFuture<String> result=queueAttachmentRetry(session,request,List.of(id),()->{
            AttachmentBatchQueue.Selection replacement;
            try(AndroidAttachmentSource source=new AndroidAttachmentSource(applicationContext,uri)){replacement=new AttachmentBatchQueue.Selection(uri.toString(),source.generation(),source.name(),source.mime(),source.size(),false);}
            catch(IOException unavailable){if(unavailable instanceof LocalizedIOException&&((LocalizedIOException)unavailable).text.key.equals("attachmentTooLarge"))throw unavailable;throw new LocalizedIOException(UiText.of("attachmentRetrySelectAgain"),unavailable);}
            if(!attachmentRetryCurrent(session))throw new LocalizedIOException(UiText.of("notConnected"));
            return session.files().retryWithSelection(id,replacement,()->attachmentRetryCurrent(session));
        });result.whenComplete((value,failure)->releaseSelections(uris));return result;
    }
    public static boolean attachmentRetryNeedsSelection(Throwable failure){
        while((failure instanceof CompletionException||failure instanceof ExecutionException)&&failure.getCause()!=null)failure=failure.getCause();
        return failure instanceof AttachmentBatchQueue.RetrySourceUnavailableException||failure instanceof LocalizedIOException&&((LocalizedIOException)failure).text.key.equals("attachmentRetrySelectAgain");
    }
    public void attachmentAction(String peer,String id,boolean outgoing,String action){
        if(action==null){fail(UiText.of("attachmentFailed"));return;}
        if(action.equals("retry")){if(outgoing)retryAttachment(peer,attachmentToken,id);else fail(UiText.of("attachmentFailed"));return;}
        if(action.equals("retryBatch")){if(outgoing)retryFailedAttachmentBatch(peer,attachmentToken,id);else fail(UiText.of("attachmentFailed"));return;}
        if(!Set.of("resume","pause","accept","reject","cancel").contains(action)){fail(UiText.of("attachmentFailed"));return;}
        if(transfers==null||!Objects.equals(peer,connectedPeerId)){fail(UiText.of("notConnected"));return;}
        ClientAttachmentTransfers selected=transfers;long token=attachmentToken;
        try{fileSelection.execute(()->{try{if(selected!=transfers||token!=attachmentToken)throw new IOException("Attachment session changed");
            CompletableFuture<Void> future=action.equals("resume")?fileReady(selected,token).thenCompose(route->{try{return selected.resume(id,outgoing);}catch(IOException failure){return failedAttachmentFuture(failure);}}):action.equals("pause")?selected.pause(id,outgoing):action.equals("accept")?selected.accept(id):action.equals("reject")?selected.reject(id):selected.cancel(id,outgoing);
            future.whenComplete((v,e)->{if(e!=null)main.post(()->{if(!destroyed)fail(attachmentError(e));});});
        }catch(Exception e){main.post(()->{if(!destroyed)fail(attachmentError(e));});}});}catch(RejectedExecutionException e){fail(UiText.of("attachmentFailed"));}
    }
    static UiText attachmentError(Throwable error){while((error instanceof CompletionException||error instanceof ExecutionException)&&error.getCause()!=null)error=error.getCause();if(error instanceof AttachmentBatchQueue.RetrySourceUnavailableException)return UiText.of("attachmentRetrySelectAgain");if(error instanceof TransferStorageException)return UiText.of(((TransferStorageException)error).reason==TransferStorageException.Reason.QUOTA?"attachmentQuotaExceeded":"attachmentStorageFull");return error instanceof LocalizedIOException?((LocalizedIOException)error).text:UiText.of("attachmentFailed");}
    private CompletableFuture<Path> attachmentPath(java.util.function.Supplier<Path> lookup){
        try{return CompletableFuture.supplyAsync(lookup,fileSelection);}
        catch(RejectedExecutionException error){CompletableFuture<Path> failed=new CompletableFuture<>();failed.completeExceptionally(error);return failed;}
    }
    public CompletableFuture<Path> attachmentPath(String peer,AttachmentInfo info){return attachmentPath(()->{
        try{Path path=store.attachmentFile(peer,info);if(!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS))throw new IOException("Attachment unavailable");return path;}
        catch(IOException e){throw new CompletionException(e);}
    });}
    public CompletableFuture<Path> attachmentPath(String peer,AttachmentRecord record){return attachmentPath(()->{
        try{Path path=store.attachmentFile(peer,record.info,record.outgoing);if(!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS))throw new IOException("Attachment unavailable");return path;}
        catch(IOException e){throw new CompletionException(e);}
    });}
    private static <T> CompletableFuture<T> failedAttachmentFuture(Throwable error){CompletableFuture<T> future=new CompletableFuture<>();future.completeExceptionally(error);return future;}
    public CompletableFuture<AttachmentLocations.Location> attachmentLocation(String peer,AttachmentRecord record){
        try{return AttachmentLocations.get(applicationContext).locate(peer,record);}catch(IOException error){return failedAttachmentFuture(error);}
    }
    public CompletableFuture<Void> exportAttachment(String peer,AttachmentRecord record,Uri uri,int pickerFlags){
        return attachmentPath(peer,record).thenCompose(path->{try{return AttachmentLocations.get(applicationContext).export(peer,record,uri,pickerFlags);}catch(IOException error){return failedAttachmentFuture(error);}});
    }
    public CompletableFuture<Void> exportAttachment(String peer,AttachmentRecord record,Uri uri){return exportAttachment(peer,record,uri,Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);}
    public CompletableFuture<Void> exportAttachment(String peer,AttachmentInfo info,Uri uri){
        try{return exportAttachment(peer,new AttachmentRecord(info,false,"received",info.size),uri);}catch(IOException error){return failedAttachmentFuture(error);}
    }
    public boolean send(String body) {
        return send(body, body);
    }
    public boolean send(String body, String draftBody) {
        if (!canSend()) { fail(UiText.of("notConnected")); return false; }
        return sendOnCurrentSession(body, draftBody);
    }
    public boolean sendTextAction(String peer, String body) {
        if (!Objects.equals(peer, selectedId) || !canSend()) return false;
        return sendOnCurrentSession(body, null);
    }
    public boolean react(String peer, String id, boolean own, String emoji, String fallback) {
        if (!Objects.equals(selectedId, peer) || !canSend()) return false;
        FramedSession wire = active;
        if (!wire.messageEventsActive()) return sendTextAction(peer, fallback);
        String root = wire.remotePublicKey();
        db(() -> store.toggleReaction(peer, id, own, emoji, root), () -> {
            refresh();
            flushReaction();
        });
        return true;
    }

    public boolean sendReply(String body, String draftBody, String reference) {
        if (!canSend()) return false;
        if (reference == null || !active.messageEventsActive()) return send(body, draftBody);
        return sendFrame(new Frame(Frame.REPLY_V1, UUID.randomUUID().toString(),
            reference + body, System.currentTimeMillis()), draftBody);
    }

    public CompletableFuture<List<ChatStore.Hit>> search(String query, boolean favorites, int offset) {
        return CompletableFuture.supplyAsync(() -> store.search(query,favorites,offset),storage);
    }

    public void favorite(String peer,String id,boolean own,boolean add) {
        if (Objects.equals(peer,selectedId)) db(() -> store.favorite(peer,id,own,add),this::refresh);
    }

    public void deleteText(String peer, String id, boolean outgoing) {
        if (Objects.equals(selectedId, peer)) db(() -> store.deleteText(peer, id, outgoing), this::refresh);
    }
    private boolean matchesNotificationSession(String peer, String generation) {
        return generation != null && connected && Objects.equals(peer, connectedPeerId) && active != null &&
                active.isReady() && generation.equals(active.connectionGeneration());
    }
    public boolean replyFromNotification(String peer, String generation, String body) {
        if (this == hub && session(peer) != this) return session(peer).replyFromNotification(peer,generation,body);
        return !savingMessage && matchesNotificationSession(peer, generation) &&
                TextLimits.canSend(body, textLimit()) && sendOnCurrentSession(body, null);
    }
    private boolean sendOnCurrentSession(String body, String draftBody) {
        Frame frame = new Frame(Frame.TEXT, UUID.randomUUID().toString(), body, System.currentTimeMillis());
        return sendFrame(frame, draftBody);
    }
    private boolean sendFrame(Frame frame, String draftBody) {
        try { ProtocolV4.encode(frame,textLimit()); } catch (IOException e) { fail(UiText.of("invalidMessage")); return false; }
        FramedSession session = active; String peerId = remoteHello.id, name = remoteHello.body;
        if (messageEventsEnabled) return enqueueText(peerId,name,session.remotePublicKey(),frame,draftBody);
        savingMessage = true; changed();
        db(() -> store.save(peerId, name, frame, true), () -> {
            savingMessage = false;
            if (draftBody != null) { savedMessageId = frame.id; savedMessagePeer = peerId; savedMessageBody = draftBody; }
            if (!session.send(frame)) db(() -> store.uncertain(peerId), this::refresh);
            changed(); refresh();
        }, () -> savingMessage = false); return true;
    }
    public void selectConversation(ChatStore.Conversation conversation) {
        if (!Objects.equals(selectedId, conversation.id)) resetHistory();
        for (ChatController lane : hub.lanes) {
            lane.selectedId = conversation.id;
            lane.selectedName = conversation.name;
        }
        hub.refresh(); changed();
    }
    public void clearConversation() {if (this == hub && focused()!=this) { focused().clearConversation(); return; } if(selectedId==null)return;String id=selectedId;if(remoteHello!=null&&Objects.equals(id,remoteHello.id))closeActive(UiText.of("connectionEnded"));
        attachmentsStopped=attachmentsStopped.handle((value,failure)->null).thenRunAsync(()->{
            AttachmentLocations locations=null;
            try{locations=AttachmentLocations.get(applicationContext);GalleryPublisher.get(applicationContext).clearPeer(id).get(30,TimeUnit.SECONDS);locations.clearPeer(id).get(30,TimeUnit.SECONDS);store.clear(id);AndroidAttachmentSource.releaseUnusedGrants(applicationContext);}
            catch(Exception failure){throw new CompletionException(failure);}
            finally{if(locations!=null)locations.finishClear(id);}
        },storage);
        attachmentsStopped.whenComplete((value,failure)->main.post(()->{if(!destroyed){if(failure!=null)fail(attachmentError(failure));refresh();}}));}
    private void refresh() {
        if (this != hub) { hub.refresh(); return; }
        if(destroyed)return;
        if(refreshingHistory){refreshHistoryAgain=true;return;}
        refreshingHistory=true;refreshHistoryAgain=false;
        String selection = selectedId; long version = trust.version();
        int limit = historyLimit;
        db(() -> {
            List<ChatStore.Conversation> saved = store.conversations();
            List<ChatStore.TrustedDevice> devices = store.trustedDevices();
            Map<String,String> checked=new HashMap<>();if(identity!=null)for(ChatStore.TrustedDevice device:devices)if(store.isVerified(device.id,identity.publicKey(),device.publicKey))checked.put(device.id,device.publicKey);
            List<ChatStore.Message> history = selection == null ? new ArrayList<>() : store.messages(selection, limit + 1);
            boolean older = history.size() > limit;
            if (older) history.remove(0);
            main.post(() -> {
                try {
                    if (destroyed) return; conversations = saved;
                    if (version == trust.version()) {for (ChatController lane : lanes) { lane.trustedDevices = devices; lane.verifiedRoots=checked; }}
                    if (Objects.equals(selection, selectedId) && limit == historyLimit) {
                        messages = scopedAttachmentProgress ? history : liveMessages(history, selection);
                        hasOlderMessages = older;
                        loadingHistory = false;
                    }
                    changed();
                }finally{
                    refreshingHistory=false;
                    if(!destroyed&&refreshHistoryAgain)refresh();
                }
            });
        }, null,()->{refreshingHistory=false;refreshHistoryAgain=false;loadingHistory=false;});
    }
    private void db(Runnable work, Runnable success) { db(work, success, null); }
    private void db(Runnable work, Runnable success, Runnable failure) {
        if (destroyed) return;
        storage.execute(() -> {
            try { work.run(); if (success != null) main.post(() -> { if (!destroyed) success.run(); }); }
            catch (RuntimeException e) { android.util.Log.e("NearbyIM", "Local record operation failed", e); main.post(() -> {
                if (!destroyed) { if (failure != null) failure.run(); closeActive(UiText.of("androidStorageStopped")); fail(UiText.of("androidStorageFailure")); }
            }); }
        });
    }
    private void fail(UiText message) { error = message; changed(); }
    public void destroy() {
        if (destroyed) return; stopAll(); destroyed = true; observer = null; lan.destroy(); bluetooth.destroy();direct.destroy();
        AndroidAvatars.get(applicationContext).unlisten(avatarListener);
        if (hub != this) { fileSelection.shutdownNow(); return; }
        for (ChatController lane : lanes) if (lane != this) {
            lane.destroy();
            attachmentsStopped = CompletableFuture.allOf(attachmentsStopped,lane.attachmentsStopped);
        }
        noiseIdentity.thenAccept(key->Arrays.fill(key,(byte)0));
        fileSelection.shutdownNow();attachmentsStopped.whenComplete((v,e)->{storage.execute(store::close);storage.shutdown();});
    }
}
