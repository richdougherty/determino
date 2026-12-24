package examples.net;

import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;

/** What a select sees of what other threads do meanwhile, and what the JDK's selector and channels refuse. */
public final class Selecting {
    private Selecting() {}

    private static volatile int x;

    private interface Io {
        void run() throws Exception;
    }

    private static Thread go(Io io) {
        Thread t = new Thread(() -> {
            try {
                io.run();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        t.start();
        return t;
    }

    /** One end of a connection, non-blocking. */
    private static SocketChannel connected() throws Exception {
        try (ServerSocketChannel server = ServerSocketChannel.open().bind(new InetSocketAddress("localhost", 0))) {
            SocketChannel c = SocketChannel.open(server.getLocalAddress());
            server.accept();
            c.configureBlocking(false);
            return c;
        }
    }

    /** Interest changed during a select, with no wakeup: a bug, as the select doesn't see it. */
    public static String interestWithoutWakeup() throws Exception {
        Selector s = Selector.open();
        SelectionKey k = connected().register(s, 0);
        Thread t = go(() -> {
            Thread.sleep(100);
            k.interestOps(SelectionKey.OP_WRITE);
        });
        int first = s.select(400);
        t.join();
        return first + " " + s.select(400);
    }

    public static String registerWithoutWakeup() throws Exception {
        Selector s = Selector.open();
        SocketChannel c = connected();
        Thread t = go(() -> {
            Thread.sleep(100);
            c.register(s, SelectionKey.OP_WRITE);
        });
        int first = s.select(400);
        t.join();
        return first + " " + s.select(400);
    }

    /** The interest changes before the select or while it waits. */
    public static String interestAsItSelects() throws Exception {
        Selector s = Selector.open();
        SelectionKey k = connected().register(s, 0);
        s.selectNow();
        Thread t = go(() -> k.interestOps(SelectionKey.OP_WRITE));
        int n = s.select(400);
        t.join();
        return n == 0 ? "not seen" : "seen";
    }

    /** What closes is seen closed only after what came before the close. */
    public static String openAfterWrite() throws Exception {
        ServerSocket server = new ServerSocket(0);
        SocketChannel c = SocketChannel.open(new InetSocketAddress("localhost", server.getLocalPort()));
        Thread t = go(() -> {
            x = 1;
            c.close();
        });
        int seen = x;
        String r = seen + (c.isOpen() ? " open" : " closed");
        t.join();
        return r;
    }

    private static String refused(Io io) {
        try {
            io.run();
            return "ok ";
        } catch (Exception e) {
            return e.getClass().getSimpleName() + " ";
        }
    }

    public static String contract() throws Exception {
        SocketChannel c = connected();
        Selector s = Selector.open();
        SelectionKey k = c.register(s, SelectionKey.OP_WRITE);
        StringBuilder b = new StringBuilder();
        b.append(s.select(key -> b.append("ready ").append(key.readyOps()).append(' '), 10));
        b.append(s.selectedKeys().size()).append(' ');
        b.append(refused(() -> s.selectedKeys().add(k)));
        b.append(refused(() -> c.configureBlocking(true)));
        k.cancel();
        b.append(c.isRegistered()).append(' ');
        b.append(refused(() -> c.register(s, SelectionKey.OP_READ)));
        s.selectNow();
        return b.append(c.isRegistered()).toString();
    }

    /** A blocking read whose channel another thread closes. */
    public static String closedWhileReading() throws Exception {
        try (ServerSocketChannel server = ServerSocketChannel.open().bind(new InetSocketAddress("localhost", 0))) {
            SocketChannel c = SocketChannel.open(server.getLocalAddress());
            go(() -> {
                Thread.sleep(50);
                c.close();
            });
            return refused(() -> c.read(ByteBuffer.allocate(1)));
        }
    }

    /** A blocking accept through the socket of a channel that doesn't block. */
    public static String acceptWithoutBlocking() throws Exception {
        try (ServerSocketChannel server = ServerSocketChannel.open().bind(new InetSocketAddress("localhost", 0))) {
            server.configureBlocking(false);
            return refused(() -> server.socket().accept()) + (server.socket() == server.socket());
        }
    }

    /** What a server's socket and channel say they support, as they list it. */
    public static String options() throws Exception {
        try (java.net.ServerSocket s = new java.net.ServerSocket();
                java.nio.channels.ServerSocketChannel c = java.nio.channels.ServerSocketChannel.open()) {
            return s.supportedOptions() + " " + c.supportedOptions();
        }
    }
}
