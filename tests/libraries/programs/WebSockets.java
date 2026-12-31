import java.net.*;
import java.nio.ByteBuffer;
import java.util.concurrent.*;
import org.java_websocket.WebSocket;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.*;
import org.java_websocket.server.WebSocketServer;

/** Java-WebSocket's own server and client: text, bytes, to all, and the end. */
public class WebSockets {
    static volatile String closed;
    public static void main(String[] a) throws Exception {
        CountDownLatch up = new CountDownLatch(1), gone = new CountDownLatch(1);
        WebSocketServer s = new WebSocketServer(new InetSocketAddress("127.0.0.1", 0), 1) {
            @Override public void onStart() { up.countDown(); }
            @Override public void onOpen(WebSocket w, ClientHandshake h) { w.send("welcome to " + h.getResourceDescriptor()); }
            @Override public void onMessage(WebSocket w, String m) { broadcast("all: " + m); }
            @Override public void onMessage(WebSocket w, ByteBuffer m) { w.send("bytes " + m.remaining()); }
            @Override public void onClose(WebSocket w, int code, String why, boolean remote) { closed = "server: closed " + code + " " + remote; gone.countDown(); }
            @Override public void onError(WebSocket w, Exception e) { System.out.println(e); }
        };
        s.start();
        up.await();
        BlockingQueue<String> got = new LinkedBlockingQueue<>();
        WebSocketClient c = new WebSocketClient(new URI("ws://127.0.0.1:" + s.getPort() + "/room")) {
            @Override public void onOpen(ServerHandshake h) { got.add("open " + h.getHttpStatus()); }
            @Override public void onMessage(String m) { got.add(m); }
            @Override public void onClose(int code, String why, boolean remote) { got.add("closed " + code); }
            @Override public void onError(Exception e) { got.add("" + e); }
        };
        c.connectBlocking();
        System.out.println(got.take() + ", " + got.take());
        c.send("hi");
        System.out.println(got.take());
        c.send(new byte[70_000]);
        System.out.println(got.take());
        c.closeBlocking();
        System.out.println(got.take());
        gone.await();
        System.out.println(closed);
        s.stop(1000);
    }
}
