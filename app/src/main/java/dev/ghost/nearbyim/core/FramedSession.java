package dev.ghost.nearbyim.core;

import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import dev.ghost.nearbyim.i18n.UiText;
import dev.ghost.nearbyim.noise.NoiseRecordChannel;

public final class FramedSession {
    public interface Listener {
        default void onMessageEvents() {}
        default void onTextLimit(int bytes) {}
        default void onReadReceiptPolicy() {}
        default void onReadReceipt(ReadReceiptPacket packet) {}
        default void onAttachment(Frame frame) { throw new IllegalStateException("Attachments unavailable"); }
        default void onTransfer(TransferPacket packet) { throw new IllegalStateException("Encrypted attachments unavailable"); }
        default void onFileRoute(FileRoutePacket packet) { throw new IllegalStateException("Automatic file routes unavailable"); }
        default void onFileLink(FileLinkPacket packet) { throw new IllegalStateException("FILE migration unavailable"); }
        default void onFailure(IOException error) {}
        /** Called only after the complete TEXT record was written, never on enqueue. */
        default void onTextWritten(String id) {}
        default void onAvatar(AvatarPacket packet) { throw new IllegalStateException("Avatars unavailable"); }
        void onHello(Frame hello); void onReady(); void onText(Frame frame); void onAck(String id); void onClosed(UiText reason);
    }
    private final TransferDiagnostics metrics=new TransferDiagnostics();
    private final StreamConnection connection;
    private final Listener listener;
    private final AuthenticatedChannel channel;
    private final NoiseRecordChannel noise;
    private final AtomicBoolean closed = new AtomicBoolean(), started = new AtomicBoolean(), notifiedReady = new AtomicBoolean();
    private final FairRecordWriter writer=new FairRecordWriter(error->close(UiText.of("sendInterrupted")));
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> daemon(r, "nearby-timeout"));
    private volatile boolean greeted, approved, remoteReady;
    private boolean fileLane;private volatile boolean fileLinkEnabled;
    private volatile TextCapability textCapability;
    private boolean messageEventsEnabled;
    private volatile boolean acceptsEvents, sendsEvents;
    private long eventOffer, eventAccept, mutationOffer, mutationAccept;
    private volatile boolean acceptsMutations, sendsMutations;
    public boolean mutationsActive() { return isReady() && sendsMutations; }

    public void enableMessageEvents() {
        if (started.get()) throw new IllegalStateException("Session started");
        messageEventsEnabled = true;
    }

    public boolean messageEventsActive() { return isReady() && sendsEvents; }

    private void eventToken(long token) {
        if (!messageEventsEnabled || noise == null || fileLane) return;
        if (token == mutationOffer && !acceptsMutations) {
            acceptsMutations = true;
            enqueueFrame(new Frame(Frame.PONG, "", "", mutationAccept));
        } else if (token == mutationAccept && !sendsMutations) {
            sendsMutations = true;
            listener.onMessageEvents();
        } else if (token == eventOffer && !acceptsEvents) {
            acceptsEvents = true;
            enqueueFrame(new Frame(Frame.PONG, "", "", eventAccept));
        } else if (token == eventAccept && !sendsEvents) {
            sendsEvents = true;
            listener.onMessageEvents();
        }
    }
    private volatile ReadReceiptCapability readReceipts;
    private volatile boolean readReceiptsEnabled;
    private volatile OutputStream output;
    private volatile long lastReadNanos = System.nanoTime();
    private final Map<String, Integer> receiving = new HashMap<>();
    private final Set<String> awaitingReceipts = new HashSet<>();
    private final List<AvatarWrite> avatarWrites=new ArrayList<>(AvatarPacket.WINDOW_CHUNKS);
    private int unpersisted;

    public FramedSession(StreamConnection connection, String localId, String nickname, DeviceIdentity identity, Listener listener) {
        this.connection = Objects.requireNonNull(connection);
        this.listener = Objects.requireNonNull(listener);
        noise=null;
        try { channel = new AuthenticatedChannel(identity, new Frame(Frame.HELLO, localId, nickname, System.currentTimeMillis())); }
        catch (IOException error) { throw new IllegalArgumentException("Invalid local identity", error); }
    }
    private FramedSession(StreamConnection connection,String localId,String nickname,DeviceIdentity identity,byte[] staticKey,boolean initiator,Listener listener,boolean avatars,boolean automaticFiles)throws IOException {
        this.connection=Objects.requireNonNull(connection);this.listener=Objects.requireNonNull(listener);channel=null;
        noise=new NoiseRecordChannel(connection,initiator,identity,localId==null?null:localId.toLowerCase(Locale.ROOT),nickname,staticKey,null,null,avatars,automaticFiles);
    }
    /** Explicit NIM4 selection; this constructor never falls back to NIM3. */
    public static FramedSession secure(StreamConnection connection,String localId,String nickname,DeviceIdentity identity,byte[] staticKey,boolean initiator,Listener listener)throws IOException {
        return secure(connection,localId,nickname,identity,staticKey,initiator,listener,false);
    }
    public static FramedSession secure(StreamConnection connection,String localId,String nickname,DeviceIdentity identity,byte[] staticKey,boolean initiator,Listener listener,boolean avatars)throws IOException {
        return secure(connection,localId,nickname,identity,staticKey,initiator,listener,avatars,false);
    }
    public static FramedSession secure(StreamConnection connection,String localId,String nickname,DeviceIdentity identity,byte[] staticKey,boolean initiator,Listener listener,boolean avatars,boolean automaticFiles)throws IOException {
        return new FramedSession(connection,localId,nickname,identity,staticKey,initiator,listener,avatars,automaticFiles);
    }
    /** Dedicated FILE streams accept no chat text, receipts, or avatar profile traffic. */
    void restrictToFileLane(){if(started.get())throw new IllegalStateException("FILE lane already started");fileLane=true;}
    /** Call only after the parent-bound, legacy-safe capability exchange succeeded. */
    void enableFileLink(){fileLinkEnabled=true;}
    private static Thread daemon(Runnable runnable, String name) { Thread t = new Thread(runnable, name); t.setDaemon(true); return t; }
    public void start() {
        if (!started.compareAndSet(false, true) || closed.get()) return;
        timer.schedule(() -> { if (!greeted) close(UiText.of("handshakeTimeout")); }, 15, TimeUnit.SECONDS);
        timer.schedule(() -> { if (!isReady()) close(UiText.of("consentTimeout")); }, 60, TimeUnit.SECONDS);
        if(noise==null)enqueue(() -> { output = connection.output(); channel.writeOffer(output); });
        daemon(this::readLoop, "nearby-reader").start();
    }
    private void readLoop() {
        try {
            InputStream input = connection.input();
            if(noise==null) {
                channel.readOffer(input);
                if (!enqueue(() -> channel.writeProof(output))) return;
                channel.readProof(input);
            }else {noise.establish();output=connection.output();if(!fileLane)textCapability=new TextCapability(noise.connectionGeneration(),time->enqueueFrame(new Frame(Frame.PONG,"","",time)),()->listener.onTextLimit(textLimit()));}
            if(noise!=null&&!fileLane){ReadReceiptCapability capability=new ReadReceiptCapability(noise.connectionGeneration(),time->enqueueFrame(new Frame(Frame.PONG,"","",time)),this::enqueueReadReceipt,listener::onReadReceiptPolicy);capability.configure(readReceiptsEnabled);readReceipts=capability;}
            if (messageEventsEnabled && noise != null && !fileLane) {
                mutationOffer = TextCapability.token(noise.connectionGeneration(), "mutations-v1-offer", 0x4553);
                mutationAccept = TextCapability.token(noise.connectionGeneration(), "mutations-v1-accept", 0x4554);
                eventOffer = TextCapability.token(noise.connectionGeneration(), "events-v1-offer", 0x4551);
                eventAccept = TextCapability.token(noise.connectionGeneration(), "events-v1-accept", 0x4552);
            }
            greeted = true; listener.onHello(noise==null?channel.remoteHello():noise.remoteHello());
            while (!closed.get()) {
                Frame frame;
                if(noise==null)frame=channel.read(input);
                else {
                    ProtocolV4.Record record=ProtocolV4.decodeRecord(noise.read(),textCapability==null?TextLimits.LEGACY_BYTES:textCapability.incoming());lastReadNanos=System.nanoTime();
                    if(record.fileLink!=null){if(!automaticFilesSupported())throw new NoiseRecordChannel.AuthenticationException("FILE migration before approval");listener.onFileLink(record.fileLink);continue;}
                    if(record.fileRoute!=null){if(!automaticFilesSupported())throw new IOException("File routing before negotiated approval");listener.onFileRoute(record.fileRoute);continue;}
                    if(record.transfer!=null){if(!isReady())throw new NoiseRecordChannel.AuthenticationException("File before approval");listener.onTransfer(record.transfer);continue;}
                    if(record.avatar!=null){if(fileLane)throw new NoiseRecordChannel.AuthenticationException("Avatar on FILE lane");if(!avatarsSupported())throw new IOException("Avatar before negotiated approval");
                        listener.onAvatar(record.avatar);
                        if(record.avatar.kind==AvatarPacket.Kind.CANCEL||record.avatar.kind==AvatarPacket.Kind.RESULT&&record.avatar.code!=AvatarPacket.Code.OK)discardAvatarWrites(record.avatar);
                        continue;}
                    frame=record.frame;
                }
                lastReadNanos = System.nanoTime();
                switch (frame.type) {
                    case Frame.READY:
                        if (remoteReady) throw new IOException("Repeated approval");
                        remoteReady = true; maybeReady(); break;
                    case Frame.REPLY_V1:
                    case Frame.EDIT_V1:
                    case Frame.RECALL_V1:
                    case Frame.REACTION_V1:
                    case Frame.TEXT:
                        if (frame.mutation() ? !acceptsMutations : frame.type != Frame.TEXT && !acceptsEvents) throw new IOException("Unnegotiated event");
                        if(fileLane)throw new NoiseRecordChannel.AuthenticationException("Text on FILE lane");
                        if (!isReady()) throw new IOException("Text before approval");
                        synchronized (receiving) {
                            if (unpersisted >= 32) throw new IOException("Too many unpersisted messages");
                            receiving.put(frame.id, receiving.getOrDefault(frame.id, 0) + 1); unpersisted++;
                        }
                        listener.onText(frame); break;
                    case Frame.READ_RECEIPT:
                        if(fileLane||!isReady()||readReceipts==null)throw new IOException("Read receipt outside chat approval");
                        ReadReceiptPacket packet=ReadReceiptPacket.decode(frame.data);
                        if(readReceipts.receive(packet))listener.onReadReceipt(packet);break;
                    case Frame.ACK:
                        if(fileLane)throw new NoiseRecordChannel.AuthenticationException("Receipt on FILE lane");
                        if (!isReady()) throw new IOException("Receipt before approval");
                        boolean known; synchronized (awaitingReceipts) { known = awaitingReceipts.remove(frame.id); }
                        if (known) listener.onAck(frame.id); break;
                    case Frame.BYE: close(UiText.of("peerEnded")); return;
                    case Frame.PING:
                        if (!isReady()) throw new IOException("Heartbeat before approval");
                        enqueueFrame(new Frame(Frame.PONG, "", "", System.currentTimeMillis())); break;
                    case Frame.PONG:
                        if (!isReady()) throw new IOException("Heartbeat before approval");
                        eventToken(frame.timestamp);
                        if(textCapability!=null)textCapability.receive(frame.timestamp);
                        if(readReceipts!=null)readReceipts.receiveToken(frame.timestamp);break;
                    default:
                        if(noise!=null&&frame.type==Frame.ATTACHMENT_V2&&isReady())listener.onTransfer(TransferCodec.read(new ByteArrayInputStream(frame.data)));
                        else if(noise==null&&frame.type>=Frame.FILE_OFFER && frame.type<=Frame.FILE_CANCEL && isReady() && channel.attachments())listener.onAttachment(frame);
                        else throw new IOException("Unexpected frame");
                }
            }
        } catch (UnsupportedProtocolException error) { close(UiText.of("attachmentUpgradeRequired")); }
        catch (IOException | RuntimeException error) {
            if(closed.get())return;
            IOException failure=error instanceof IOException?(IOException)error:new IOException(error);
            if(fileLane&&noise!=null&&noise.verified()&&!(failure instanceof NoiseRecordChannel.AuthenticationException))failure=new NoiseRecordChannel.AuthenticationException("Invalid authenticated FILE record",failure);
            listener.onFailure(failure);close(UiText.of("disconnected"));
        }
    }
    public void approve() {
        if (!greeted || approved || closed.get()) return;
        enqueue(() -> {
            if (approved) return;
            // Consent exists before the peer can observe READY. The single writer
            // still ensures any queued TEXT follows these READY bytes.
            approved = true;
            writeFrame(new Frame(Frame.READY, "", "", System.currentTimeMillis()));
            maybeReady();
        });
    }
    private void maybeReady() {
        if (isReady() && notifiedReady.compareAndSet(false, true)) {
            lastReadNanos = System.nanoTime();
            timer.scheduleWithFixedDelay(() -> {
                if (TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - lastReadNanos) >= 20) close(UiText.of("peerUnresponsive"));
                else enqueueFrame(new Frame(Frame.PING, "", "", System.currentTimeMillis()));
            }, 5, 5, TimeUnit.SECONDS);
            listener.onReady();
            if (messageEventsEnabled && noise != null && !fileLane) {
                enqueueFrame(new Frame(Frame.PONG, "", "", eventOffer));
                enqueueFrame(new Frame(Frame.PONG, "", "", mutationOffer));
            }
            if(textCapability!=null)textCapability.start();
            if(readReceipts!=null)readReceipts.start();
        }
    }
    public void setReadReceiptsEnabled(boolean enabled){readReceiptsEnabled=enabled;ReadReceiptCapability capability=readReceipts;if(capability!=null)capability.configure(enabled);}
    public boolean readReceiptsActive(){ReadReceiptCapability capability=readReceipts;return isReady()&&!fileLane&&capability!=null&&capability.active();}
    public boolean currentReadReceipt(ReadReceiptPacket packet){ReadReceiptCapability capability=readReceipts;return readReceiptsActive()&&capability.current(packet);}
    public boolean sendReadReceipts(List<String> ids){ReadReceiptCapability capability=readReceipts;return readReceiptsActive()&&capability.send(ids);}
    public boolean acknowledgeReadReceipt(ReadReceiptPacket packet){ReadReceiptCapability capability=readReceipts;return readReceiptsActive()&&capability.acknowledge(packet);}
    public void readReceiptPersisted(ReadReceiptPacket packet){ReadReceiptCapability capability=readReceipts;if(capability!=null)capability.persisted(packet);}
    private boolean enqueueReadReceipt(ReadReceiptPacket packet,java.util.function.BooleanSupplier current){
        if(fileLane||!isReady()||noise==null)return false;
        try{byte[] bytes=ProtocolV4.encode(new Frame(Frame.READ_RECEIPT,"","",0,0,packet.encode()));return enqueue(()->{if(current.getAsBoolean())noise.write(bytes);},bytes.length+256,false);}
        catch(IOException invalid){return false;}
    }
    public boolean attachmentsSupported() { return isReady() && (noise!=null||channel.attachments()); }
    public boolean attachmentsV2(){return isReady()&&noise!=null;}
    public boolean avatarsSupported(){return isReady()&&noise!=null&&noise.avatarsSupported();}
    public boolean automaticFilesSupported(){return isReady()&&noise!=null&&noise.automaticFilesSupported();}
    public boolean sendFileRoute(FileRoutePacket packet){
        if(!automaticFilesSupported())return false;
        try{byte[] bytes=ProtocolV4.encodeFileRoute(packet);return enqueue(()->noise.write(bytes),bytes.length+256,false);}catch(IOException|IllegalArgumentException invalid){return false;}
    }
    public boolean sendFileLink(FileLinkPacket packet){return sendFileLink(packet,()->true);}
    boolean sendFileLink(FileLinkPacket packet,java.util.function.BooleanSupplier current){
        if(!fileLinkEnabled||!automaticFilesSupported())return false;
        try{byte[] bytes=ProtocolV4.encodeFileLink(packet);boolean fifo=packet.kind==FileLinkPacket.Kind.PROBE_START||packet.kind==FileLinkPacket.Kind.PROBE_DATA||packet.kind==FileLinkPacket.Kind.PROBE_END||packet.kind==FileLinkPacket.Kind.PAUSE;
            return enqueue(()->{if(current.getAsBoolean())noise.write(bytes);},bytes.length+256,fifo);
        }catch(IOException invalid){return false;}
    }
    public String connectionGeneration(){return noise==null?null:noise.connectionGeneration();}
    public SocketPath socketPath(){return isReady()&&!fileLane?connection.socketPath():null;}
    public int attachmentChunkSize() { return noise==null?channel.chunkSize():TransferLimits.DATA_BYTES; }
    public long attachmentSizeLimit() { return noise==null?channel.fileSize():TransferLimits.MAX_FILE_BYTES; }
    public boolean sendAttachment(Frame frame) {
        if(noise!=null||!attachmentsSupported() || frame.type<Frame.FILE_OFFER || frame.type>Frame.FILE_CANCEL)return false;
        return enqueueFrame(frame);
    }
    public boolean sendTransfer(TransferPacket packet){return sendTransfer(packet,()->{});}
    boolean sendTransfer(TransferPacket packet,Runnable written) {
        if(!attachmentsV2())return false;
        try {byte[] plaintext=ProtocolV4.encodeTransfer(packet);return enqueue(()->{noise.write(plaintext);written.run();},plaintext.length+256,true);}
        catch(IOException error){close(UiText.of("attachmentFailed"));return false;}
    }
    public boolean sendAvatar(AvatarPacket packet) {
        if(!avatarsSupported())return false;
        try{byte[] plaintext=ProtocolV4.encodeAvatar(packet);
            if(packet.kind==AvatarPacket.Kind.CHUNK){
                AvatarWrite write=new AvatarWrite(packet,plaintext);
                synchronized(avatarWrites){if(avatarWrites.size()>=AvatarPacket.WINDOW_CHUNKS)return false;avatarWrites.add(write);}
                if(enqueue(write,plaintext.length+256,true))return true;
                synchronized(avatarWrites){avatarWrites.remove(write);write.plaintext=null;}return false;
            }
            if(packet.kind==AvatarPacket.Kind.CANCEL||packet.kind==AvatarPacket.Kind.RESULT&&packet.code!=AvatarPacket.Code.OK)discardAvatarWrites(packet);
            return enqueue(()->noise.write(plaintext),plaintext.length+256,false);
        }
        catch(IOException|IllegalArgumentException invalid){return false;}
    }
    /** Release queued canceled PNG bytes while allowing an active encrypted record to finish. */
    private void discardAvatarWrites(AvatarPacket packet){
        synchronized(avatarWrites){Iterator<AvatarWrite> writes=avatarWrites.iterator();while(writes.hasNext()){
            AvatarWrite write=writes.next();if(write.revision==packet.revision&&write.id.equals(packet.transferId)&&write.hash.equals(packet.avatarHash)){write.plaintext=null;writes.remove();}
        }}
    }
    /** Used before an automatic handoff to avoid discarding an unconfirmed write. */
    public boolean hasOutstandingText() {
        synchronized (awaitingReceipts) { if (!awaitingReceipts.isEmpty()) return true; }
        synchronized (receiving) { return unpersisted != 0; }
    }

    /** BYE is already a NIM record. Bound the write even if the other device stops reading. */
    public void finish(UiText reason) {
        if (!greeted || closed.get()) { close(reason); return; }
        try {
            timer.schedule(() -> close(reason), 1, TimeUnit.SECONDS);
            if (!enqueue(() -> {
                try { writeFrame(new Frame(Frame.BYE, "", "", System.currentTimeMillis())); }
                finally { close(reason); }
            })) close(reason);
        } catch (RejectedExecutionException stopped) { close(reason); }
    }

    public boolean send(Frame frame) {
        if (fileLane || !isReady()) return false;
        try {
            if (frame.type == Frame.TEXT) Protocol.validate(frame, textLimit());
            else if (frame.mutation() && sendsMutations) ProtocolV4.encode(frame, textLimit());
            else if (sendsEvents && (frame.type == Frame.REACTION_V1 || frame.type == Frame.REPLY_V1))
                ProtocolV4.encode(frame, textLimit());
            else return false;
        } catch (IOException invalid) { return false; }
        synchronized (awaitingReceipts) { if (awaitingReceipts.size() >= 32 || !awaitingReceipts.add(frame.id)) return false; }
        if (enqueueFrame(frame)) return true;
        synchronized (awaitingReceipts) { awaitingReceipts.remove(frame.id); } return false;
    }
    public void acknowledge(String id) {
        if (!isReady()) return;
        synchronized (receiving) {
            Integer count = receiving.get(id); if (count == null) return;
            if (count == 1) receiving.remove(id); else receiving.put(id, count - 1); unpersisted--;
        }
        enqueueFrame(new Frame(Frame.ACK, id, "", System.currentTimeMillis()));
    }
    private interface Write { void run() throws IOException; }
    private final class AvatarWrite implements Write {
        final String id,hash;final long revision;byte[] plaintext;
        AvatarWrite(AvatarPacket packet,byte[] plaintext){id=packet.transferId;hash=packet.avatarHash;revision=packet.revision;this.plaintext=plaintext;}
        public void run()throws IOException {
            byte[] record;synchronized(avatarWrites){avatarWrites.remove(this);record=plaintext;plaintext=null;}
            if(record!=null)noise.write(record);
        }
    }
    public int textLimit(){return textCapability==null?TextLimits.LEGACY_BYTES:textCapability.outgoing();}
    private void writeFrame(Frame frame)throws IOException {if(noise==null)channel.write(output,frame);else noise.write(ProtocolV4.encode(frame,textLimit()));}
    private boolean enqueueFrame(Frame frame) {
        if (noise != null) {
            try {
                byte[] bytes = ProtocolV4.encode(frame, textLimit());
                boolean file = frame.type >= Frame.FILE_OFFER && frame.type <= Frame.READ_RECEIPT;
                return enqueue(() -> {
                    noise.write(bytes);
                    if (frame.type == Frame.TEXT || frame.type == Frame.REPLY_V1) listener.onTextWritten(frame.id);
                }, bytes.length + 256, file);
            } catch (IOException invalid) { return false; }
        }
        return enqueue(()->{writeFrame(frame);if(frame.type==Frame.TEXT)listener.onTextWritten(frame.id);},frame.data.length+frame.body.length()*2+256,frame.type>=Frame.FILE_OFFER);
    }
    private boolean enqueue(Write operation) {
        return enqueue(operation,512,false);
    }
    private boolean enqueue(Write operation,int retainedBytes,boolean file) {
        if (closed.get()) return false;
        long enqueued=System.nanoTime();
        if(writer.submit(()->{metrics.record(TransferDiagnostics.Stage.WRITER_QUEUE,System.nanoTime()-enqueued,retainedBytes);if(!closed.get())operation.run();},retainedBytes,file))return true;
        close(UiText.of("messageQueueFull"));return false;
    }
    public void close(UiText reason) {
        if (!closed.compareAndSet(false, true)) return;
        try { connection.close(); } catch (IOException ignored) {}
        timer.shutdownNow(); writer.close();
        ReadReceiptCapability capability=readReceipts;if(capability!=null)capability.close();
        synchronized(avatarWrites){for(AvatarWrite write:avatarWrites)write.plaintext=null;avatarWrites.clear();}
        if(noise!=null)try{noise.close();}catch(IOException ignored){}
        synchronized(receiving){receiving.clear();unpersisted=0;}synchronized(awaitingReceipts){awaitingReceipts.clear();}
        listener.onClosed(reason);
    }
    /** Available only after proof verification, including during onHello. */
    public String remotePublicKey() { return noise==null?channel.remotePublicKey():noise.remotePublicKey(); }
    public boolean isReady() { return greeted && approved && remoteReady && !closed.get(); }
    public String diagnostics(){return "protocol="+(noise==null?"NIM3":"NIM4")+"\nend_to_end_encrypted="+endToEndEncrypted()+"\ntext_send_limit_bytes="+textLimit()+"\ntext_receive_limit_bytes="+(textCapability==null?TextLimits.LEGACY_BYTES:textCapability.incoming())+"\nwriter_pending_bytes="+writer.pendingBytes()+"\n"+metrics.snapshot("framed_session")+(noise==null?"":noise.diagnostics());}
    public boolean endToEndEncrypted(){return isReady()&&noise!=null&&noise.verified();}
}
