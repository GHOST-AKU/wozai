package dev.ghost.nearbyim.core;
import dev.ghost.nearbyim.i18n.UiText;
import java.net.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
/** Full production FramedSession peer, rather than a fixture-specific capability implementation. */
public final class TerminalLongTextPeer implements FramedSession.Listener {
    private static final String BODY="中".repeat(10922)+"ab";
    private final CountDownLatch received=new CountDownLatch(1),receipt=new CountDownLatch(1),
            readByRust=new CountDownLatch(1),readStoredByRust=new CountDownLatch(1);
    private final String id=UUID.randomUUID().toString();
    private final CountDownLatch closed = new CountDownLatch(1);
    private FramedSession wire;private boolean sent,readOffered;
    private volatile String incomingId;
    public static void main(String[] args)throws Exception{
        try(ServerSocket server=new ServerSocket(0,1,InetAddress.getLoopbackAddress())){
            server.setSoTimeout(15000);Files.writeString(Path.of(args[0]),Integer.toString(server.getLocalPort()));
            Socket socket=server.accept();TerminalLongTextPeer peer=new TerminalLongTextPeer();
            StreamConnection connection=new StreamConnection(){public InputStream input()throws IOException{return socket.getInputStream();}public OutputStream output()throws IOException{return socket.getOutputStream();}public String label(){return "long text fixture";}public void close()throws IOException{socket.close();}};
            peer.wire=FramedSession.secure(connection,UUID.randomUUID().toString(),"Java long text",DeviceIdentity.generate(),new byte[32],false,peer);
            peer.wire.setReadReceiptsEnabled(true);
            try {
                peer.wire.start();
                if (!peer.received.await(15, TimeUnit.SECONDS) || !peer.receipt.await(5, TimeUnit.SECONDS)
                        || !peer.readByRust.await(5, TimeUnit.SECONDS) || !peer.readStoredByRust.await(5, TimeUnit.SECONDS))
                    throw new AssertionError("Incomplete 32 KiB or read receipt exchange");
                if (!peer.closed.await(8, TimeUnit.SECONDS)) throw new AssertionError("Rust did not close");
            }
            finally{peer.wire.close(UiText.EMPTY);}
        }
    }
    public void onHello(Frame frame){wire.approve();}public void onReady(){}
    public void onTextLimit(int bytes){maybeSend();}
    private void maybeSend(){if(!sent&&received.getCount()==0&&wire.textLimit()==32768){sent=true;if(!wire.send(new Frame(Frame.TEXT,id,BODY,1)))throw new AssertionError("32KiB send rejected");}}
    public void onText(Frame frame){if(!frame.body.equals(BODY))throw new AssertionError("Long text altered");incomingId=frame.id;wire.acknowledge(frame.id);received.countDown();maybeSend();offerRead();}
    public void onReadReceiptPolicy() { offerRead(); }
    private synchronized void offerRead() {
        if (!readOffered && incomingId != null && wire.readReceiptsActive()) {
            if (!wire.sendReadReceipts(List.of(incomingId))) throw new AssertionError("Cannot report text as read");
            readOffered = true;
        }
    }
    public void onReadReceipt(ReadReceiptPacket packet) {
        if (packet.kind == ReadReceiptPacket.READ && packet.ids.equals(List.of(id))) {
            if (!wire.acknowledgeReadReceipt(packet)) throw new AssertionError("Cannot acknowledge read receipt");
            readByRust.countDown();
        } else if (packet.kind == ReadReceiptPacket.ACK && packet.ids.equals(List.of(incomingId))) {
            wire.readReceiptPersisted(packet);
            readStoredByRust.countDown();
        }
    }
    public void onAck(String saved){if(saved.equals(id))receipt.countDown();}public void onClosed(UiText reason){closed.countDown();}
}
