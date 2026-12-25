package examples.net;

import java.io.Closeable;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;

/**
 * What the other end of a connection sees once this one has been closed: each way of closing, with data unread or not. Run
 * on a JVM, {@link #main} prints what it answers there (Linux).
 */
public class Resets {
    /** Calls of the other end's, {@code r} a read and {@code w} a write; answers {@code .} for the end, or done. */
    private static String calls(Socket s, SocketChannel c, String calls) throws InterruptedException {
        StringBuilder b = new StringBuilder();
        for (char call : calls.toCharArray()) {
            b.append(b.isEmpty() ? "" : " ");
            try {
                if (call == 'w') {
                    if (s != null) {
                        s.getOutputStream().write(1);
                    } else {
                        c.write(ByteBuffer.wrap(new byte[] {1}));
                    }
                    b.append("wrote");
                } else {
                    int n = s != null ? s.getInputStream().read(new byte[4]) : c.read(ByteBuffer.allocate(4));
                    b.append(n < 0 ? "end" : n);
                }
            } catch (IOException e) {
                b.append(e.getMessage().replace("Connection reset by peer", "RESET").replace("Connection reset", "reset")
                        .replace("Broken pipe", "broken"));
            }
            Thread.sleep(5);
        }
        return b.toString();
    }

    /**
     * An end closed: a {@code socket}, a {@code channel}, or one that a selector has ({@code selected}), of the {@code linger}
     * given (-1: unset).
     */
    public static String closed(String kind, int linger, boolean unread) throws Exception {
        try (ServerSocketChannel server = ServerSocketChannel.open().bind(new InetSocketAddress("localhost", 0));
                Selector selector = Selector.open()) {
            Socket s = null;
            SocketChannel c = null;
            Closeable end;
            if (kind.equals("socket")) {
                end = s = new Socket("localhost", ((InetSocketAddress) server.getLocalAddress()).getPort());
                if (linger >= 0) {
                    s.setSoLinger(true, linger);
                }
            } else {
                end = c = SocketChannel.open(server.getLocalAddress());
                if (linger >= 0) {
                    c.setOption(StandardSocketOptions.SO_LINGER, linger);
                }
                if (kind.equals("selected")) {
                    c.configureBlocking(false);
                    c.register(selector, SelectionKey.OP_READ);
                }
            }
            try (SocketChannel other = server.accept()) {
                if (unread) {
                    other.write(ByteBuffer.wrap(new byte[] {5}));
                }
                Thread.sleep(20);
                end.close();
                selector.selectNow();
                Thread.sleep(20);
                return calls(null, other, "rr");
            }
        }
    }

    public static void main(String[] args) throws Exception {
        for (String kind : new String[] {"socket", "channel", "selected"}) {
            for (int linger : new int[] {-1, 0, 1}) {
                for (boolean unread : new boolean[] {false, true}) {
                    System.out.println(kind + ", " + linger + ", " + unread + ", " + closed(kind, linger, unread));
                }
            }
        }
    }
}
