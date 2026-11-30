package dev.ghost.wozai;

import dev.ghost.nearbyim.core.*;
import dev.ghost.nearbyim.storage.TrustPolicy;
import dev.ghost.nearbyim.i18n.UiText;
import dev.ghost.nearbyim.i18n.LanguageRegistry;
import dev.ghost.nearbyim.i18n.LocalizedIOException;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

/** All session, consent and disk mutations run on one bounded model executor. */
public final class DesktopClient implements AutoCloseable {
    public record Listening(int port, List<String> endpoints) { }
    public record State(String phase, DesktopStore.Peer peer, Listening listening, List<DesktopStore.Peer> history, boolean bluetoothListening, String transport) { }
    public record Request(long token, DesktopStore.Peer peer, String publicKey) { }
    public interface Listener {
        void changed(State state);
        void request(Request request);
        void notice(UiText text);
        default void attachmentProgress(String peer){}
        default void avatarChanged(String publicKey){}
    }
    private final DesktopStore store;
    private final DesktopIdentity.Identity identity;
    private final byte[] noiseIdentity;
    private AvatarStore ownAvatar;
    private CompletableFuture<Void> attachmentsStopped=CompletableFuture.completedFuture(null);
    private final Listener listener;
    private final TrustPolicy policy = new TrustPolicy();
    private final TransferStorageBudget attachmentStorage;
    private record Feedback(AttachmentRecord record,TransferProgress progress){}
    private final ConcurrentHashMap<String,Feedback> transferProgress=new ConcurrentHashMap<>();
    private final ExecutorService model = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(256), r -> daemon(r, "wozai-model"), new ThreadPoolExecutor.AbortPolicy());
    private volatile boolean closed;
    private final ThreadPoolExecutor attachmentIO=new ThreadPoolExecutor(0,1,15,TimeUnit.SECONDS,new ArrayBlockingQueue<>(4),r->daemon(r,"wozai-attachment-io"),new ThreadPoolExecutor.AbortPolicy());
    private volatile ServerSocket server;
    private volatile Socket connecting;
    private volatile DesktopBluetooth.Connection connectingBluetooth;
    private volatile DesktopBluetooth.Server bluetoothServer;
    private String connectingPeer;
    private PendingText pendingText;
    private record PendingText(String peerId, String root, String text, CompletableFuture<Boolean> result) { }

    private long generation;
    private volatile Session current;
    private Listening listening;
    private volatile String phase = "idle";
    private List<DesktopStore.Peer> lastHistory = List.of();
    private static Thread daemon(Runnable r, String name) { Thread t = new Thread(r, name); t.setDaemon(true); return t; }
    public DesktopClient(DesktopStore store, DesktopIdentity.Identity identity, Listener listener) throws IOException {
        this.store = store; this.identity = identity; this.listener = listener;
        readReceiptsEnabled=Boolean.parseBoolean(store.setting("readReceipts","true"));
        store.invalidateLocalVerifications(identity.signer().publicKey());
        store.nickname();
        long quota=TransferStorageBudget.DEFAULT_QUOTA;try{quota=Long.parseLong(store.setting("attachmentQuota",Long.toString(quota)));}catch(NumberFormatException invalid){}if(quota<0)quota=TransferStorageBudget.DEFAULT_QUOTA;attachmentStorage=new TransferStorageBudget(store.attachmentsRoot(),quota);
        noiseIdentity=DesktopNoiseIdentity.load(store.attachmentsRoot().getParent().resolve("noise-static-v4.properties"),identity.signer());
    }
    private <T> CompletableFuture<T> submit(Callable<T> task) {
        CompletableFuture<T> result = new CompletableFuture<>();
        try {
            model.execute(() -> {
                if (closed) { result.completeExceptionally(new LocalizedIOException(UiText.of("disconnected"))); return; }
                try { result.complete(task.call()); }
                catch (Exception e) { result.completeExceptionally(e); }
            });
        } catch (RejectedExecutionException e) { result.completeExceptionally(e); }
        return result;
    }
    private void event(Runnable r) {
        try { model.execute(() -> { if (!closed) r.run(); }); }
        catch (RejectedExecutionException e) {
            // Stop the wire immediately if the disk/model cannot keep up.
            Session session = current; if (session != null) session.wire.close(UiText.of("busy"));
        }
    }
    public boolean canObserveMessages(String peer){Session live=current;return readReceiptsEnabled&&(live==null||live.peer==null||!live.peer.id().equals(peer)||live.wire.readReceiptsActive());}
    public boolean readReceiptsEnabled(){return readReceiptsEnabled;}
    private volatile boolean readReceiptsEnabled;
    private final java.util.concurrent.atomic.AtomicBoolean readPolicyNoticeQueued=new java.util.concurrent.atomic.AtomicBoolean();
    public CompletableFuture<Void> setReadReceiptsEnabled(boolean enabled){
        // Disable queued network records before waiting for the model/disk executor.
        readReceiptsEnabled=false;Session live=current;if(live!=null)live.wire.setReadReceiptsEnabled(false);
        return submit(()->{if(!enabled)store.clearPendingReads();store.setSetting("readReceipts",Boolean.toString(enabled));readReceiptsEnabled=enabled;if(current!=null)current.wire.setReadReceiptsEnabled(enabled);flushReadReceipts();return null;});
    }
    public CompletableFuture<Void> observedMessages(String peer,List<String> ids){
        List<String> batch=List.copyOf(ids.subList(0,Math.min(32,ids.size())));
        return submit(()->{if(!readReceiptsEnabled)return null;if(current!=null&&current.peer!=null&&current.peer.id().equals(peer)&&!current.wire.readReceiptsActive())return null;store.observed(peer,batch);flushReadReceipts();return null;});
    }
    private void flushReadReceipts(){
        Session live=current;if(live==null||live.peer==null||!live.wire.readReceiptsActive())return;
        try{List<String> ids=store.pendingReads(live.peer.id());if(!ids.isEmpty())live.wire.sendReadReceipts(ids);}catch(IOException error){failure();}
    }
    public CompletableFuture<Void> refresh() { return submit(() -> {
        if (listening != null) listening = new Listening(listening.port(), lanEndpoints(listening.port()));
        publish(); return null;
    }); }
    private AvatarStore ownAvatars()throws IOException {
        if(ownAvatar==null)ownAvatar=new AvatarStore(store.attachmentsRoot().getParent().resolve("avatars"),identity.signer().publicKey());
        return ownAvatar;
    }
    public CompletableFuture<AvatarSnapshot> localAvatar(){return submit(()->ownAvatars().snapshot());}
    public CompletableFuture<AvatarSnapshot> avatar(String publicKey){return submit(()->new AvatarStore(store.attachmentsRoot().getParent().resolve("avatars"),publicKey).snapshot());}
    public CompletableFuture<AvatarSnapshot> saveAvatar(long expectedRevision,byte[] png){
        byte[] image=png==null?null:png.clone();
        return submit(()->{AvatarSnapshot snapshot=ownAvatars().save(expectedRevision,image);localAvatarChanged();return snapshot;});
    }
    public CompletableFuture<AvatarSnapshot> resetAvatar(long expectedRevision){return submit(()->{AvatarSnapshot snapshot=ownAvatars().reset(expectedRevision);localAvatarChanged();return snapshot;});}
    private void localAvatarChanged(){
        listener.avatarChanged(identity.signer().publicKey());
        Session session=current;if(session!=null&&session.avatars!=null)session.avatars.localChanged();
    }
    private void publish() {
        try { lastHistory = store.peers(); listener.changed(new State(phase, current == null ? null : current.peer, listening, lastHistory, bluetoothServer != null, current == null ? "" : current.transport)); }
        catch (IOException e) { failure(); }
    }
    private void failure() {
        disconnectNow();
        // The failed store must not be read again to tell the UI that the wire is closed.
        listener.changed(new State(phase, null, listening, lastHistory, bluetoothServer != null, ""));
        listener.notice(UiText.of("storageFailure"));
    }
    public CompletableFuture<Listening> listen() {
        return submit(() -> {
            if (listening != null) return listening;
            ServerSocket opened = new ServerSocket(0); server = opened;
            listening = new Listening(opened.getLocalPort(), lanEndpoints(opened.getLocalPort()));
            daemon(() -> {
                try {
                    while (server == opened && !closed) {
                        Socket socket = opened.accept();
                        if (!LocalEndpoint.isLocal(socket.getInetAddress())) { socket.close(); continue; }
                        socket.setTcpNoDelay(true); socket.setKeepAlive(true);
                        try { model.execute(() -> {
                            if (closed || server != opened || current != null || phase.equals("connecting")) closeSocket(socket);
                            else attach(socket, true, null, "");
                        }); } catch (RejectedExecutionException e) { closeSocket(socket); }
                    }
                } catch (IOException e) {
                    event(() -> { if (server == opened) { stopServer(); publish(); listener.notice(UiText.of("listenFailed")); } });
                }
            }, "wozai-accept").start();
            publish(); return listening;
        });
    }
    private static List<String> lanEndpoints(int port) {
        List<String> result = new ArrayList<>();
        try {
            for (NetworkInterface iface : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!DesktopFileRoutes.ordinary(iface)) continue;
                for (InetAddress address : Collections.list(iface.getInetAddresses()))
                    if (LocalEndpoint.isLocal(address) && !address.getHostAddress().contains("%")) result.add(endpoint(address, port));
            }
        } catch (SocketException unavailable) { }
        return List.copyOf(result);
    }
    public CompletableFuture<Void> stopListening() { return submit(() -> { stopServer(); publish(); return null; }); }
    private void stopServer() {
        ServerSocket previous = server; server = null; listening = null;
        if (previous != null) try { previous.close(); } catch (IOException ignored) { }
    }
    public CompletableFuture<Void> connect(String text, String expectedId) {
        String canonicalId = expectedId == null ? null : DesktopStore.uuid(expectedId);
        return submit(() -> { dial(text, canonicalId); return null; });
    }
    private void dial(String text, String expectedId) throws IOException {
        if (current != null || phase.equals("connecting")) throw new LocalizedIOException(UiText.of("busy"));
        if (text.startsWith("bluetooth:")) {
            dialBluetooth(text.substring(10), expectedId);
            return;
        }
        LocalEndpoint target = LocalEndpoint.parse(text);
        long attempt = ++generation, trustVersion = policy.version();
        Socket socket = new Socket(); connecting = socket; connectingPeer = expectedId;
        phase = "connecting"; publish();
        daemon(() -> {
            try {
                socket.connect(new InetSocketAddress(target.address, target.port), 8000);
                socket.setTcpNoDelay(true); socket.setKeepAlive(true);
                event(() -> {
                    if (attempt != generation || closed) { closeSocket(socket); return; }
                    connecting = null; connectingPeer = null; attach(socket, false, expectedId, text, trustVersion);
                });
            } catch (IOException e) {
                closeSocket(socket);
                event(() -> { if (attempt == generation) { disconnectNow(); publish(); listener.notice(UiText.of("connectFailed")); } });
            }
        }, "wozai-connect").start();
    }
    private final class Session implements FramedSession.Listener {
        final long token = ++generation;
        final boolean incoming;
        final String expectedId, target, transport;
        final long trustVersion;
        final FramedSession wire;
        DesktopStore.Peer peer;
        TrustPolicy.Authorization authorization;
        volatile ClientAttachmentTransfers transfers;
        volatile AutomaticFileRoutes files;
        volatile CompletableFuture<Void> filePause=CompletableFuture.completedFuture(null);
        final java.util.concurrent.atomic.AtomicInteger selectionPreparing=new java.util.concurrent.atomic.AtomicInteger();
        volatile AvatarSync avatars;
        final ArrayDeque<AvatarPacket> pendingAvatars=new ArrayDeque<>();
        boolean preparing;
        volatile boolean identityVerified;
        Session(StreamConnection connection, boolean incoming, String expectedId, String target, long trustVersion) throws IOException {
            this.incoming = incoming; this.expectedId = expectedId; this.target = target; this.trustVersion = trustVersion; this.transport = connection.label().equals("Bluetooth") ? "bluetooth" : "lan";
            String nickname = store.nickname();
            wire = FramedSession.secure(connection, identity.id(), nickname, identity.signer(),noiseIdentity,!incoming,this,true,true);wire.setReadReceiptsEnabled(readReceiptsEnabled);
        }
        public void onHello(Frame hello) { event(() -> {
            if (current != this) return;
            if (policy.version() != trustVersion) { reject("canceled"); return; }
            // Normalize only after authentication; the signed offer keeps its original bytes.
            String peerId = DesktopStore.uuid(hello.id);
            if (peerId.equalsIgnoreCase(identity.id()) || expectedId != null && !expectedId.equals(peerId)) { reject("identityChanged"); return; }
            try {
                DesktopStore.Peer saved = store.peer(peerId);
                String pin = saved == null || saved.publicKey().isEmpty() ? null : saved.publicKey();
                authorization = policy.begin(peerId, wire.remotePublicKey(), pin, !incoming, true);
                peer = new DesktopStore.Peer(peerId, hello.body, pin == null ? "" : pin, target.isEmpty() && saved != null ? saved.endpoint() : target);
                if (authorization.decision == TrustPolicy.Decision.IDENTITY_CHANGED) { store.clearVerification(peerId);reject("identityChanged"); return; }
                phase = "consent"; publish();
                if (authorization.decision == TrustPolicy.Decision.APPROVE) approveAfterFiles();
                else listener.request(new Request(token, peer, wire.remotePublicKey()));
            } catch (IOException | RuntimeException e) { failure(); }
        }); }
        void approveAfterFiles() {
            if(current!=this||preparing)return;preparing=true;
            attachmentsStopped.handle((ignored,stopFailure)->null).thenRun(()->event(()->{
                if(current!=this||!policy.ready(authorization))return;
                try {
                    java.nio.file.Path directory=store.attachmentDirectory(peer.id());String localRoot=identity.signer().fingerprint(),remoteRoot=DeviceIdentity.fingerprint(wire.remotePublicKey());
                    AttachmentTransferV2.SourceResolver sources=checkpoint->{String saved=checkpoint.sourceReference();
                        if(saved.startsWith("snapshot:\n"))return OwnedSnapshotSource.restore(directory.resolve(".sources-v2"),saved,checkpoint.key().sourceGeneration());
                        FileAttachmentSource source=new FileAttachmentSource(java.nio.file.Paths.get(java.net.URI.create(saved.split("\n",2)[0])),checkpoint.key().sourceGeneration());
                        if(!saved.equals(source.persistentReference())){source.close();throw new LocalizedIOException(UiText.of("attachmentSourceChanged"));}return source;};
                    files=new AutomaticFileRoutes(wire,identity.id(),store.nickname(),identity.signer(),noiseIdentity,peer.id(),authorization.publicKey,transport,
                            ()->current==Session.this&&phase.equals("ready")&&policy.ready(authorization)&&(!wire.isReady()||wire.endToEndEncrypted()),
                            new DesktopFileRoutes(),new AutomaticFileRoutes.Listener(){
                                public void receive(TransferPacket packet){receive(packet,()->true);}
                                public void receive(TransferPacket packet,java.util.function.BooleanSupplier live){ClientAttachmentTransfers target=transfers;if(current!=Session.this||target==null)return;try{target.receive(packet,()->current==Session.this&&live.getAsBoolean());}catch(IOException failure){if(current==Session.this&&live.getAsBoolean())files.abort();}}
                                public void changed(){if(current==Session.this&&peer!=null)listener.attachmentProgress(peer.id());}
                                public boolean busy(){ClientAttachmentTransfers target=transfers;return selectionPreparing.get()!=0||target!=null&&target.hasActive();}
                                public void failed(IOException failure){
                                    ClientAttachmentTransfers target=transfers;
                                    if(current==Session.this&&target!=null)filePause=CompletableFuture.allOf(filePause,target.pauseOnDisconnect());
                                    event(()->{if(current==Session.this)listener.notice(UiText.of("attachmentFailed"));});
                                }
                            });
                    AttachmentTransferV2 engine=new AttachmentTransferV2(directory,localRoot,remoteRoot,wire.connectionGeneration(),transport.equals("bluetooth"),new AttachmentTransferV2.Wire(){
                        public boolean send(TransferPacket packet){return files.send(packet);}public void abort(){files.abort();}public boolean recoverableDisconnect(){return true;}
                        public boolean highBandwidth(){return files.highBandwidth();}
                        public boolean restoreOffer(TransferPacket packet){return files.sendRecoveryOffer(packet);}
                    },new AttachmentTransferV2.Listener(){
                        public void changed(AttachmentRecord record)throws IOException{store.attachment(peer.id(),routed(record));event(()->publish());}
                        public void progress(AttachmentRecord record,TransferProgress progress){
                            if(current!=Session.this)return;String key=peer.id()+":"+record.info.id+":"+record.outgoing;
                            if(!record.active()&&!record.resumable()){transferProgress.remove(key);return;}
                            try{transferProgress.put(key,new Feedback(routed(record),progress));listener.attachmentProgress(peer.id());}catch(IOException invalid){files.abort();}
                        }
                    },attachmentStorage);
                    transfers=new ClientAttachmentTransfers(directory,engine,sources);
                    transfers.batchListener(record->{store.attachment(peer.id(),routed(record));event(()->publish());});wire.approve();
                }catch(Exception failure){DesktopClient.this.failure();}
            }));
        }
        public void onReady() { event(() -> {
            if (current != this || !wire.endToEndEncrypted()) return;
            if (!policy.ready(authorization)) { reject("canceled"); return; }
            try {
                final String[] pin = {peer.publicKey()};
                policy.persist(authorization, () -> pin[0] = authorization.publicKey);
                peer = new DesktopStore.Peer(peer.id(), peer.name(), pin[0], peer.endpoint());
                store.peer(peer);
                if(transfers==null||!transfers.v2())throw new IOException("File reader not prepared before approval");
                identityVerified=store.isVerified(peer.id(),identity.signer().publicKey(),authorization.publicKey);
                phase = "ready";
                for(DesktopStore.Message message:store.messages(peer.id()))if(message.attachment()!=null)files.rememberHistory(message.attachment());files.attachFiles(transfers);files.start();startAvatars();publish();
                sendPending(this);
            } catch (IOException e) { failure(); }
        }); }
        public void onReadReceiptPolicy(){if(readPolicyNoticeQueued.compareAndSet(false,true))event(()->{readPolicyNoticeQueued.set(false);flushReadReceipts();});}
        public void onReadReceipt(ReadReceiptPacket packet){event(()->{
            if(current!=this||peer==null||!wire.currentReadReceipt(packet))return;
            try{if(packet.kind==ReadReceiptPacket.READ){store.read(peer.id(),packet.ids);wire.acknowledgeReadReceipt(packet);publish();}
                else{store.readAcknowledged(peer.id(),packet.ids);wire.readReceiptPersisted(packet);}}
            catch(IOException error){failure();}
        });}
        public void onTextLimit(int bytes){event(()->{if(current==this)publish();});}
        void startAvatars() {
            if(!wire.avatarsSupported()||authorization.publicKey.equals(identity.signer().publicKey())){pendingAvatars.clear();return;}
            try {
                AvatarStore remote=new AvatarStore(store.attachmentsRoot().getParent().resolve("avatars"),authorization.publicKey);
                avatars=new AvatarSync(ownAvatars(),remote,wire::sendAvatar,new AvatarSync.Listener(){
                    public void onChanged(AvatarSnapshot snapshot){event(()->{if(current==Session.this&&avatars!=null&&policy.ready(authorization))listener.avatarChanged(authorization.publicKey);});}
                    public void onProtocolError(IOException error){if(current==Session.this)wire.close(UiText.of("disconnected"));}
                });
                avatars.start();while(!pendingAvatars.isEmpty())if(!avatars.receive(pendingAvatars.removeFirst())){wire.close(UiText.of("busy"));break;}
            }catch(IOException|RuntimeException unavailable){pendingAvatars.clear();listener.notice(UiText.of("avatarSaveFailed"));}
        }
        public void onAvatar(AvatarPacket packet){event(()->{
            if(current!=this||!wire.avatarsSupported())return;
            if(avatars!=null){if(!avatars.receive(packet))wire.close(UiText.of("busy"));}
            else if(!phase.equals("ready")){if(pendingAvatars.size()>=8)wire.close(UiText.of("busy"));else pendingAvatars.addLast(packet);}
        });}
        public void onAttachment(Frame frame){event(()->{if(current==this&&transfers!=null)transfers.receive(frame);});}
        AttachmentRecord routed(AttachmentRecord record)throws IOException{return files==null?record:files.decorate(record);}
        public void onFileLink(FileLinkPacket packet){event(()->{AutomaticFileRoutes routes=files;if(current==this&&routes!=null)routes.receiveFileLink(packet);});}
        public void onFileRoute(FileRoutePacket packet){event(()->{AutomaticFileRoutes routes=files;if(current==this&&routes!=null)routes.receiveControl(packet);});}
        public void onTransfer(TransferPacket packet){AutomaticFileRoutes routes=files;if(current==this&&routes!=null)routes.receiveChatTransfer(packet);}
        public void onText(Frame frame) { event(() -> {
            if (current != this || peer == null || !wire.isReady()) return;
            try {
                store.receive(peer.id(), frame.id, frame.body, frame.timestamp);
                wire.acknowledge(frame.id); publish();
            } catch (IOException e) { failure(); }
        }); }
        public void onTextWritten(String id) { event(()->{
            if(current!=this||peer==null)return;
            try{store.sent(peer.id(),id);publish();}catch(IOException error){failure();}
        }); }
        public void onAck(String id) { event(() -> {
            if (current != this || peer == null) return;
            try { store.acknowledge(peer.id(), id); publish(); }
            catch (IOException e) { failure(); }
        }); }
        public void onFailure(IOException error){AutomaticFileRoutes routes=files;if(current==this&&routes!=null)routes.parentFailure(error);}
        public void onClosed(UiText reason) { event(() -> {
            if (current != this) return;
            if(files!=null&&java.util.Set.of("disconnected","sendInterrupted","peerUnresponsive").contains(reason.key)&&files.parentClosed()){
                publish();listener.notice(UiText.of("fileRecoveringLan"));
                files.parentRecoveryFinished().whenComplete((value,error)->event(()->{if(current==Session.this){disconnectNow();publish();}}));return;
            }
            disconnectNow(); publish(); listener.notice(reason.key.isEmpty() ? UiText.of("disconnected") : reason);
        }); }
        void reject(String key) { disconnectNow(); publish(); listener.notice(UiText.of(key)); }
    }
    private void attach(Socket socket, boolean incoming, String expectedId, String target) {
        attach(socket, incoming, expectedId, target, policy.version());
    }
    private void attach(Socket socket, boolean incoming, String expectedId, String target, long trustVersion) {
        attach(wrap(socket),incoming,expectedId,target,trustVersion);
    }
    private void attach(StreamConnection connection,boolean incoming,String expectedId,String target,long trustVersion) {
        try { current = new Session(connection, incoming, expectedId, target, trustVersion); phase = "handshake"; current.wire.start(); publish(); }
        catch (IOException | RuntimeException e) { closeConnection(connection); disconnectNow(); publish(); listener.notice(UiText.of("connectFailed")); }
    }
    public CompletableFuture<Void> approve(Request request, boolean remember) { return submit(() -> {
        if (current != null && current.token == request.token() && policy.approve(current.authorization, remember)) current.approveAfterFiles();
        return null;
    }); }
    public CompletableFuture<Void> reject(Request request) { return submit(() -> {
        if (current != null && current.token == request.token()) { disconnectNow(); publish(); }
        return null;
    }); }
    public CompletableFuture<Boolean> send(String text) {
        return submit(() -> sendNow(null, text));
    }

    /** Reconnects only to a remembered root. Text remains a draft until local send admission. */
    public CompletableFuture<Boolean> sendWhenReady(String peerId, String text, String discoveredEndpoint) {
        String expected = DesktopStore.uuid(peerId);
        CompletableFuture<Boolean> result = new CompletableFuture<>();
        submit(() -> {
            if (current != null) {
                result.complete(sendNow(expected, text));
                return null;
            }
            if (!phase.equals("idle") || pendingText != null) {
                result.complete(false);
                return null;
            }
            DesktopStore.Peer saved = store.peer(expected);
            if (saved == null || saved.publicKey().isEmpty()) {
                result.complete(false);
                return null;
            }
            String endpoint = discoveredEndpoint == null || discoveredEndpoint.isBlank() ? saved.endpoint() : discoveredEndpoint;
            if (endpoint.isBlank()) {
                result.complete(false);
                return null;
            }
            ProtocolV4.encode(new Frame(Frame.TEXT, UUID.randomUUID().toString(), text, System.currentTimeMillis()), textLimit());
            pendingText = new PendingText(expected, saved.publicKey(), text, result);
            try { dial(endpoint, expected); }
            catch (IOException | RuntimeException error) { pendingText = null; throw error; }
            CompletableFuture.delayedExecutor(12, TimeUnit.SECONDS).execute(() -> event(() -> {
                if (pendingText != null && pendingText.result() == result) {
                    disconnectNow();
                    publish();
                }
            }));
            return null;
        }).whenComplete((unused, error) -> { if (error != null) result.completeExceptionally(error); });
        return result;
    }

    private void sendPending(Session session) {
        PendingText pending = pendingText;
        pendingText = null;
        if (pending == null || pending.result().isDone()) return;
        if (session.incoming || !pending.peerId().equals(session.peer.id()) || !pending.root().equals(session.authorization.publicKey)) {
            pending.result().complete(false);
            return;
        }
        try { pending.result().complete(sendNow(pending.peerId(), pending.text())); }
        catch (IOException error) { pending.result().completeExceptionally(error); }
    }

    private boolean sendNow(String expected, String text) throws IOException {
        Session session = current;
        if (session == null || !phase.equals("ready") || !session.wire.isReady()
                || !policy.ready(session.authorization) || (expected != null && !expected.equals(session.peer.id()))) return false;
        Frame frame = new Frame(Frame.TEXT, UUID.randomUUID().toString(), text, System.currentTimeMillis());
        ProtocolV4.encode(frame, session.wire.textLimit());
        try {
            store.save(session.peer.id(), new DesktopStore.Message(frame.id, text, frame.timestamp, true, "pending"));
            boolean sent = session.wire.send(frame);
            if (!sent) store.status(session.peer.id(), frame.id, "unknown");
            publish();
            return sent;
        } catch (IOException e) { failure(); throw e; }
    }
    private <T> CompletableFuture<T> withFiles(Session session,Callable<CompletableFuture<T>> operation){return withFiles(session,false,operation);}
    private <T> CompletableFuture<T> withFiles(Session session,boolean fresh,Callable<CompletableFuture<T>> operation){
        AutomaticFileRoutes routes=session.files;
        if(routes==null)return CompletableFuture.failedFuture(new LocalizedIOException(UiText.of("notConnected")));
        return session.filePause.thenCompose(paused->fresh?routes.prepareNewBatch():routes.ensureReady()).thenCompose(route->session.filePause.thenCompose(paused->submit(()->{
            if(current!=session||!phase.equals("ready")||!session.wire.isReady()||!policy.ready(session.authorization)||routes.route().isEmpty())throw new LocalizedIOException(UiText.of("notConnected"));
            return operation.call();
        }).thenCompose(value->value)));
    }
    public CompletableFuture<String> sendAttachment(String peerId,java.nio.file.Path file){return submit(()->{
        Session session=retrySession(peerId,null);
        if(!session.wire.attachmentsSupported())throw new LocalizedIOException(UiText.of("notConnected"));
        return session;
    }).thenCompose(session->withFiles(session,true,()->{
        if(!java.nio.file.Files.isRegularFile(file))throw new LocalizedIOException(UiText.of("attachmentFailed"));
        String name=file.getFileName().toString();String mime=java.nio.file.Files.probeContentType(file);if(mime==null||!mime.matches("[A-Za-z0-9!#$&^_.+/-]{1,127}"))mime="application/octet-stream";
        if(java.nio.file.Files.size(file)>session.wire.attachmentSizeLimit())throw new LocalizedIOException(UiText.of("attachmentTooLarge"));
        return session.transfers.offer(new FileAttachmentSource(file),name,mime);
    }));}
    public CompletableFuture<String> sendAttachments(String peerId,List<java.nio.file.Path> paths){return sendAttachments(peerId,null,paths);}
    public CompletableFuture<String> sendAttachments(IdentityVerification expected,List<java.nio.file.Path> paths){if(expected==null)return CompletableFuture.failedFuture(new LocalizedIOException(UiText.of("notConnected")));return sendAttachments(expected.peerId,expected,paths);}
    private CompletableFuture<String> sendAttachments(String peerId,IdentityVerification expected,List<java.nio.file.Path> paths){
        List<java.nio.file.Path> selected=List.copyOf(paths);
        if(selected.isEmpty()||selected.size()>AttachmentBatchQueue.MAX_PENDING)return CompletableFuture.failedFuture(new LocalizedIOException(UiText.of("attachmentBatchLimit",AttachmentBatchQueue.MAX_PENDING)));
        return submit(()->{
            Session session=current;if(expected!=null&&!verificationCurrent(expected)||session==null||session.peer==null||!session.peer.id().equals(peerId)||!phase.equals("ready")||session.transfers==null||!session.wire.isReady())throw new LocalizedIOException(UiText.of("notConnected"));return session;
        }).thenCompose(session->{
            session.selectionPreparing.incrementAndGet();
            CompletableFuture<List<AttachmentBatchQueue.Selection>> selection;
            try{selection=CompletableFuture.supplyAsync(()->{
            List<AttachmentBatchQueue.Selection> descriptions=new ArrayList<>();
            for(java.nio.file.Path path:selected){if(closed)throw new CompletionException(new IOException("Client closed"));try{descriptions.add(AttachmentBatchQueue.selectFile(path));}catch(IOException unavailable){
                String name=path.getFileName()==null?"attachment":path.getFileName().toString();descriptions.add(new AttachmentBatchQueue.Selection("unavailable:"+path.toUri(),UUID.randomUUID().toString(),name,"application/octet-stream",0,true));
            }}return descriptions;
        },attachmentIO);}catch(RejectedExecutionException unavailable){session.selectionPreparing.decrementAndGet();return CompletableFuture.failedFuture(unavailable);}
            return selection.whenComplete((value,error)->session.selectionPreparing.decrementAndGet()).thenCompose(descriptions->withFiles(session,true,()->{
            if(expected!=null&&!verificationCurrent(expected))throw new LocalizedIOException(UiText.of("notConnected"));
            return session.transfers.enqueue(descriptions);
        }));});
    }
    public List<AttachmentBatchQueue.Item> batchItems(String peerId){Session session=current;return session==null||session.peer==null||!session.peer.id().equals(peerId)||session.transfers==null?List.of():session.transfers.batchItems();}
    public AttachmentBatchQueue.RetryState retryState(String peerId,String id){
        Session session=current;return session==null||session.peer==null||!session.peer.id().equals(peerId)||session.transfers==null?AttachmentBatchQueue.RetryState.UNAVAILABLE:session.transfers.retryState(id);
    }
    public boolean hasRetryableBatch(String peerId,String id){
        Session session=current;return session!=null&&session.peer!=null&&session.peer.id().equals(peerId)&&session.transfers!=null&&session.transfers.hasRetryableBatch(id);
    }
    private record RetryContext(Session session,IdentityVerification identity,String failedId){}
    private Session retrySession(String peerId,IdentityVerification expected)throws IOException {
        Session session=current;
        if(session==null||session.peer==null||!session.peer.id().equals(peerId)||!phase.equals("ready")||session.transfers==null||!session.transfers.v2()||!session.wire.isReady()||!session.wire.endToEndEncrypted()||!policy.canVerify(session.authorization)||expected!=null&&!verificationCurrent(expected))throw new LocalizedIOException(UiText.of("notConnected"));
        return session;
    }
    private void failedAttachment(String peerId,String id)throws IOException {
        String canonical=DesktopStore.uuid(id);
        boolean failed=store.messages(peerId).stream().anyMatch(message->message.id().equals(canonical)&&message.outgoing()&&message.attachment()!=null&&message.attachment().outgoing&&message.attachment().info.version==2&&message.attachment().state.equals("failed"));
        if(!failed)throw new LocalizedIOException(UiText.of("attachmentRetryNone"));
    }
    private CompletableFuture<RetryContext> retryContext(String peerId,IdentityVerification expected,String failedId){return submit(()->{
        Session session=retrySession(peerId,expected);failedAttachment(peerId,failedId);
        IdentityVerification captured=expected==null?verificationNow(peerId):expected;
        if(captured==null)throw new LocalizedIOException(UiText.of("notConnected"));
        return new RetryContext(session,captured,DesktopStore.uuid(failedId));
    });}
    private void retryCurrent(RetryContext context)throws IOException {
        if(retrySession(context.identity().peerId,context.identity())!=context.session())throw new LocalizedIOException(UiText.of("notConnected"));
    }
    private boolean retryAdmissionCurrent(RetryContext context){try{retryCurrent(context);return true;}catch(IOException stale){return false;}}
    private <T> CompletableFuture<T> retryCall(RetryContext context,Callable<CompletableFuture<T>> operation){return withFiles(context.session(),()->{
        retryCurrent(context);failedAttachment(context.identity().peerId,context.failedId());return operation.call();
    }).thenCompose(value->submit(()->{retryCurrent(context);return value;}));}
    public CompletableFuture<String> retryAttachment(String peerId,String failedId){return retryAttachment(peerId,null,failedId);}
    public CompletableFuture<String> retryAttachment(IdentityVerification expected,String failedId){
        return expected==null?CompletableFuture.failedFuture(new LocalizedIOException(UiText.of("notConnected"))):retryAttachment(expected.peerId,expected,failedId);
    }
    private CompletableFuture<String> retryAttachment(String peerId,IdentityVerification expected,String failedId){
        return retryContext(peerId,expected,failedId).thenCompose(context->retryCall(context,()->context.session().transfers.retry(context.failedId(),()->retryAdmissionCurrent(context))));
    }
    public CompletableFuture<AttachmentBatchQueue.RetryBatchResult> retryFailedBatch(String peerId,String failedId){return retryFailedBatch(peerId,null,failedId);}
    public CompletableFuture<AttachmentBatchQueue.RetryBatchResult> retryFailedBatch(IdentityVerification expected,String failedId){
        return expected==null?CompletableFuture.failedFuture(new LocalizedIOException(UiText.of("notConnected"))):retryFailedBatch(expected.peerId,expected,failedId);
    }
    private CompletableFuture<AttachmentBatchQueue.RetryBatchResult> retryFailedBatch(String peerId,IdentityVerification expected,String failedId){
        return retryContext(peerId,expected,failedId).thenCompose(context->retryCall(context,()->context.session().transfers.retryFailedBatch(context.failedId(),()->retryAdmissionCurrent(context))));
    }
    public CompletableFuture<String> retryAttachmentWithSelection(IdentityVerification expected,String failedId,java.nio.file.Path replacement){
        if(expected==null)return CompletableFuture.failedFuture(new LocalizedIOException(UiText.of("notConnected")));
        return retryContext(expected.peerId,expected,failedId).thenCompose(context->CompletableFuture.supplyAsync(()->{
            try {if(closed)throw new LocalizedIOException(UiText.of("disconnected"));return AttachmentBatchQueue.selectFile(replacement);}
            catch(IOException error){throw new CompletionException(error);}
        },attachmentIO).thenCompose(selection->retryCall(context,()->context.session().transfers.retryWithSelection(context.failedId(),selection,()->retryAdmissionCurrent(context)))));
    }
    public CompletableFuture<Void> resumeBatch(String peerId){return submit(()->retrySession(peerId,null)).thenCompose(session->withFiles(session,()->session.transfers.resumeBatch()));}
    public CompletableFuture<Void> batchAction(String peer,String action){
        if(action.equals("resume"))return resumeBatch(peer);
        return submit(()->{Session s=current;if(s==null||s.peer==null||!s.peer.id().equals(peer)||s.transfers==null)throw new LocalizedIOException(UiText.of("notConnected"));if(action.equals("pause"))return s.transfers.pauseBatch();if(action.equals("cancel"))return s.transfers.cancelBatch();throw new IOException("Unknown attachment batch action");}).thenCompose(value->value);
    }
    public CompletableFuture<java.nio.file.Path> attachmentLocation(String peerId,AttachmentRecord record){return submit(()->{
        java.nio.file.Path exported=store.exportLocation(peerId,record);
        if(exported!=null){if(!java.nio.file.Files.isRegularFile(exported))throw new LocalizedIOException(UiText.of("attachmentSavedFileMissing"));return exported;}
        return store.attachmentNamedFile(peerId,record);
    });}
    public CompletableFuture<java.nio.file.Path> attachmentOpenPath(String peerId,AttachmentRecord record){return submit(()->store.attachmentNamedFile(peerId,record));}
    public CompletableFuture<Void> exportAttachment(String peerId,AttachmentRecord record,java.nio.file.Path destination){
        java.nio.file.Path target=destination.toAbsolutePath().normalize();
        return attachmentPath(peerId,record).thenAcceptAsync(source->{try{
            if(closed)throw new IOException("Client closed");
            if(source.equals(target)||java.nio.file.Files.exists(target,java.nio.file.LinkOption.NOFOLLOW_LINKS)&&!java.nio.file.Files.isSymbolicLink(target)&&java.nio.file.Files.isSameFile(source,target)){
                VerifiedAttachmentCopy.copy(source,OutputStream.nullOutputStream(),record.info,()->closed);store.exportLocation(peerId,record,target);return;
            }
            java.nio.file.Path temporary=java.nio.file.Files.createTempFile(target.getParent(),".wozai-export-",".tmp");
            try{
                AtomicFiles.privatePermissions(temporary,false);
                try(OutputStream output=java.nio.file.Files.newOutputStream(temporary)){VerifiedAttachmentCopy.copy(source,output,record.info,()->closed);}
                try(var channel=java.nio.channels.FileChannel.open(temporary,java.nio.file.StandardOpenOption.WRITE)){channel.force(true);}
                if(closed)throw new IOException("Client closed");
                try{java.nio.file.Files.move(temporary,target,java.nio.file.StandardCopyOption.ATOMIC_MOVE,java.nio.file.StandardCopyOption.REPLACE_EXISTING);}
                catch(java.nio.file.AtomicMoveNotSupportedException unsupported){java.nio.file.Files.move(temporary,target,java.nio.file.StandardCopyOption.REPLACE_EXISTING);}
                store.exportLocation(peerId,record,target);
            }finally{java.nio.file.Files.deleteIfExists(temporary);}
        }catch(IOException failure){throw new CompletionException(failure);}},attachmentIO);
    }
    public CompletableFuture<Void> attachmentAction(String peerId,String id,boolean outgoing,String action){
        if(action.equals("resume"))return submit(()->retrySession(peerId,null)).thenCompose(session->withFiles(session,()->session.transfers.resume(id,outgoing)));
        return submit(()->{
        Session session=current;if(session==null||session.peer==null||!session.peer.id().equals(peerId)||session.transfers==null)throw new LocalizedIOException(UiText.of("notConnected"));
        if(action.equals("resume"))return session.transfers.resume(id,outgoing);if(action.equals("pause"))return session.transfers.pause(id,outgoing);if(action.equals("accept"))return session.transfers.accept(id);if(action.equals("reject"))return session.transfers.reject(id);if(action.equals("cancel"))return session.transfers.cancel(id,outgoing);throw new IOException("Unknown attachment action");
    }).thenCompose(future->future);}
    public CompletableFuture<java.nio.file.Path> attachmentPath(String peerId,AttachmentInfo info){return submit(()->{
        java.nio.file.Path file=store.attachmentFile(peerId,info);if(!java.nio.file.Files.isRegularFile(file,java.nio.file.LinkOption.NOFOLLOW_LINKS))throw new LocalizedIOException(UiText.of("attachmentUnavailable"));return file;
    });}
    public CompletableFuture<java.nio.file.Path> attachmentPath(String peerId,AttachmentRecord record){return submit(()->{
        java.nio.file.Path file=store.attachmentFile(peerId,record.info,record.outgoing);if(!java.nio.file.Files.isRegularFile(file,java.nio.file.LinkOption.NOFOLLOW_LINKS))throw new LocalizedIOException(UiText.of("attachmentUnavailable"));return file;
    });}
    public CompletableFuture<List<DesktopStore.Message>> messages(String id) { return submit(() -> liveMessages(id,store.messages(id))); }
    public CompletableFuture<String> draft(String id) { return submit(() -> store.draft(id)); }
    public int textLimit(){Session session=current;return session==null?TextLimits.LEGACY_BYTES:session.wire.textLimit();}
    public CompletableFuture<Void> draft(String id, String text) { return submit(() -> { store.draft(id, text); return null; }); }
    public CompletableFuture<Void> setting(String key, String value) { return submit(() -> { store.setSetting(key, value); return null; }); }
    public String transferDiagnostics(String peerId){
        ServerSocket listeningServer=server;
        Session session=current;if(session==null||session.peer==null||!session.peer.id().equals(peerId))return "diagnostics_schema=1\nendpoint=desktop\nversion="+LanguageRegistry.VERSION+"\nactive_session=false\nlan_listen_port="+(listeningServer==null?0:listeningServer.getLocalPort())+"\n";
        ClientAttachmentTransfers files=session.transfers;
        return "diagnostics_schema=1\nendpoint=desktop\nversion="+LanguageRegistry.VERSION+"\ntransport="+session.transport+"\nlan_listen_port="+(listeningServer==null?0:listeningServer.getLocalPort())+"\n"+session.wire.diagnostics()+(session.files==null?"":session.files.diagnostics())+(files==null?"":files.diagnostics());
    }
    public TransferPath attachmentTransferPath(String peer,AttachmentRecord record){
        if(record==null)return TransferPath.NONE;
        Session session=current;boolean ready=session!=null&&session.peer!=null&&session.peer.id().equals(peer)&&phase.equals("ready")&&session.files!=null;
        if(ready&&(record.active()||record.resumable())&&session.files.activityPath()!=null)return session.files.activityPath();
        return TransferPath.forAttachment(ready?session.files.route():"",ready,record);
    }
    public String fileTransport(String peer){Session session=current;return session!=null&&session.peer!=null&&session.peer.id().equals(peer)&&session.files!=null?session.files.route():"";}
    public TransferProgress transferProgress(String peer,AttachmentRecord record){Feedback value=transferProgress.get(peer+":"+record.info.id+":"+record.outgoing);return value==null?TransferProgress.UNKNOWN:value.progress();}
    public boolean endToEndEncrypted(String peer){Session session=current;return session!=null&&session.peer!=null&&session.peer.id().equals(peer)&&session.wire.endToEndEncrypted();}
    public boolean identityVerified(String peer){Session session=current;return endToEndEncrypted(peer)&&session!=null&&session.identityVerified;}
    public boolean verificationCurrent(IdentityVerification expected){
        Session session=current;return expected!=null&&session!=null&&session.peer!=null&&policy.canVerify(session.authorization)&&session.wire.endToEndEncrypted()&&expected.peerId.equals(session.peer.id())&&expected.localRoot.equals(identity.signer().publicKey())&&expected.remoteRoot.equals(session.authorization.publicKey)&&expected.generation.equals(session.wire.connectionGeneration());
    }
    public CompletableFuture<IdentityVerification> verification(String peer){return submit(()->verificationNow(peer));}
    private IdentityVerification verificationNow(String peer)throws Exception {
        Session session=current;if(session==null||session.peer==null||!session.peer.id().equals(peer)||!phase.equals("ready")||!session.wire.endToEndEncrypted()||!policy.canVerify(session.authorization))return null;
        String local=identity.signer().publicKey(),remote=session.authorization.publicKey;
        return new IdentityVerification(peer,local,remote,session.wire.connectionGeneration(),store.isVerified(peer,local,remote));
    }
    public CompletableFuture<Boolean> verifyIdentity(IdentityVerification expected,String scanned){return submit(()->{
        if(expected==null||!expected.sameIdentity(verificationNow(expected.peerId))||scanned!=null&&!expected.code.matchesQr(scanned))return false;
        Session session=current;DesktopStore.Peer saved=store.peer(expected.peerId);
        if(saved!=null&&!saved.publicKey().isEmpty()&&!saved.publicKey().equals(expected.remoteRoot))return false;
        boolean persisted=policy.verify(session.authorization,()->{
            if(!session.wire.endToEndEncrypted())throw new CancellationException("Verification session closed");
            try{
                session.peer=new DesktopStore.Peer(session.peer.id(),session.peer.name(),expected.remoteRoot,session.peer.endpoint());
                store.peer(session.peer);store.markVerified(expected.peerId,expected.localRoot,expected.remoteRoot);
            }catch(IOException failure){throw new UncheckedIOException(failure);}
        });
        if(persisted){session.identityVerified=true;publish();}return persisted;
    });}
    public List<DesktopStore.Message> liveMessages(String peer,List<DesktopStore.Message> history){
        List<DesktopStore.Message> values=new ArrayList<>(history.size());
        for(DesktopStore.Message message:history){AttachmentRecord previous=message.attachment();Feedback value=previous==null?null:transferProgress.get(peer+":"+previous.info.id+":"+previous.outgoing);
            if(value!=null&&previous.mayReplace(value.record())){AttachmentRecord record=value.record();
                if(record.route.isEmpty()&&!previous.route.isEmpty())try{record=record.withRoute(previous.route);}catch(IOException invalid){values.add(message);continue;}
                String status=record.outgoing?(record.state.equals("delivered")?"delivered":record.active()?"pending":"unknown"):message.status();
                values.add(new DesktopStore.Message(message.id(),message.body(),message.time(),message.outgoing(),status,message.senderTime(),record));
            }else values.add(message);
        }return values;
    }
    public long attachmentQuota(){return attachmentStorage.quota();}
    public CompletableFuture<Void> attachmentQuota(long bytes){return submit(()->{try{attachmentStorage.quota(bytes);store.setSetting("attachmentQuota",Long.toString(bytes));return null;}catch(TransferStorageException error){throw new LocalizedIOException(UiText.of("attachmentQuotaInUse"),error);}});}
    public CompletableFuture<Void> revoke(String peerId) { final String id = DesktopStore.uuid(peerId); return submit(() -> {
        policy.revoke(id); store.revoke(id);
        if (id.equals(connectingPeer) || current != null && (id.equals(current.expectedId) || current.peer != null && current.peer.id().equals(id))) disconnectNow();
        attachmentsStopped.handle((value,failure)->null).get(5,TimeUnit.SECONDS);
        for(AttachmentRecord record:AttachmentTransferV2.cancelPending(store.attachmentDirectory(id)))store.attachment(id,record);
        publish(); return null;
    }); }
    public CompletableFuture<Void> clear(String id) { return submit(() -> {if(current!=null&&current.peer!=null&&current.peer.id().equals(id))disconnectNow();attachmentsStopped.handle((value,failure)->null).get(5,TimeUnit.SECONDS);store.clear(id); publish(); return null; }); }
    public CompletableFuture<Void> disconnect() { return submit(() -> { disconnectNow(); publish(); return null; }); }
    private void disconnectNow() {
        PendingText pending = pendingText;
        pendingText = null;
        if (pending != null) pending.result().complete(false);
        ++generation; closeSocket(connecting); connecting = null; closeConnection(connectingBluetooth); connectingBluetooth=null; connectingPeer = null;
        Session previous = current; current = null; phase = "idle";
        transferProgress.clear();
        if (previous != null) {
            if(previous.files!=null)previous.files.close();
            if(previous.avatars!=null){previous.avatars.close();previous.avatars=null;}previous.pendingAvatars.clear();
            if(previous.transfers!=null){CompletableFuture<Void> stopped=previous.transfers.shutdown();attachmentsStopped=CompletableFuture.allOf(attachmentsStopped,stopped);try{stopped.get(5,TimeUnit.SECONDS);}catch(Exception e){listener.notice(UiText.of("attachmentFailed"));}}
            policy.cancel(previous.authorization); previous.wire.close(UiText.of("disconnected"));
            if (previous.peer != null) try { store.unknown(previous.peer.id()); }
            catch (IOException e) { listener.notice(UiText.of("storageFailure")); }
        }
    }
    public void close() {
        if (closed) return;
        try { submit(() -> { stopServer(); stopBluetoothServer(); disconnectNow(); closed = true; return null; }).get(5, TimeUnit.SECONDS); }
        catch (Exception e) { closed = true; stopServer(); stopBluetoothServer(); closeSocket(connecting); closeConnection(connectingBluetooth); Session s = current; if (s != null){if(s.files!=null)s.files.close();if(s.avatars!=null)s.avatars.close();s.wire.close(UiText.of("disconnected"));} }
        finally { attachmentIO.shutdown();try{attachmentIO.awaitTermination(5,TimeUnit.SECONDS);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();}model.shutdownNow();Arrays.fill(noiseIdentity,(byte)0); }
    }
    public CompletableFuture<Map<String,DesktopStore.Message>> summaries() { return submit(() -> {
        Map<String,DesktopStore.Message> values=new HashMap<>(); for(var peer:store.peers()) { var messages=store.messages(peer.id()); if(!messages.isEmpty())values.put(peer.id(),messages.get(messages.size()-1)); } return values;
    }); }
    public CompletableFuture<Void> listenBluetooth() { return submit(() -> {
        if (bluetoothServer != null) return null;
        DesktopBluetooth.Server opened=DesktopBluetooth.listen(); bluetoothServer=opened;
        daemon(() -> {
            try { while(bluetoothServer==opened && !closed) {
                DesktopBluetooth.Connection connection=opened.accept();
                try { model.execute(() -> { if(closed||bluetoothServer!=opened||current!=null||phase.equals("connecting"))closeConnection(connection); else attach(connection,true,null,connection.routeKey(),policy.version()); }); }
                catch(RejectedExecutionException e) { closeConnection(connection); }
            } } catch(IOException e) { event(() -> { if(bluetoothServer==opened) { stopBluetoothServer(); publish(); listener.notice(UiText.of("bluetoothFailed")); } }); }
        },"wozai-bluetooth-accept").start(); publish(); return null;
    }); }
    public CompletableFuture<Void> stopBluetoothListening() { return submit(() -> { stopBluetoothServer(); publish(); return null; }); }
    private void stopBluetoothServer() { var previous=bluetoothServer; bluetoothServer=null; if(previous!=null)try { previous.close(); } catch(IOException ignored) { } }
    private void dialBluetooth(String address, String expectedId) throws IOException {
        String normalized=DesktopBluetooth.normalizeAddress(address);
        DesktopBluetooth.Connection connection=DesktopBluetooth.openConnection(normalized);
        long attempt=++generation, trustVersion=policy.version(); connectingBluetooth=connection; connectingPeer=expectedId; phase="connecting"; publish();
        daemon(() -> {
            try { connection.connect(30000); event(() -> { if(attempt!=generation||closed) { closeConnection(connection); return; } connectingBluetooth=null; connectingPeer=null; attach(connection,false,expectedId,connection.routeKey(),trustVersion); }); }
            catch(IOException e) { closeConnection(connection); event(() -> { if(attempt==generation) { disconnectNow(); publish(); listener.notice(UiText.of("bluetoothFailed")); } }); }
        },"wozai-bluetooth-connect").start();
    }
    // All byte transports enter the same signed identity, consent and receipt pipeline.
    CompletableFuture<Void> acceptConnection(StreamConnection connection,String route) { return submit(() -> {
        if(current!=null||phase.equals("connecting"))closeConnection(connection); else attach(connection,true,null,route,policy.version()); return null;
    }); }
    private static void closeConnection(StreamConnection connection) { if(connection!=null)try { connection.close(); } catch(IOException ignored) { } }
    public static String endpoint(InetAddress address, int port) {
        String ip = address.getHostAddress(); return (ip.contains(":") ? "[" + ip + "]" : ip) + ":" + port;
    }
    private static void closeSocket(Socket s) { if (s != null) try { s.close(); } catch (IOException ignored) { } }
    private static StreamConnection wrap(Socket socket) { return new StreamConnection() {
        public InputStream input() throws IOException { return socket.getInputStream(); }
        public OutputStream output() throws IOException { return socket.getOutputStream(); }
        public String label() { return "LAN"; }
        public SocketPath socketPath(){return SocketPath.from(socket,DesktopWifiGateway.matches(socket.getLocalAddress(),socket.getInetAddress()));}
        public void close() throws IOException { socket.close(); }
    }; }
}
