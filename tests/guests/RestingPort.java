import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;

/**
 * The port of a connection that this side closed first: who can have it again at once, by SO_REUSEADDR of the one before and
 * of the one after, and which call says no: for a client's port, and for a server's. Then after how long the client's port
 * connects to the same place again.
 */
public class RestingPort {
    static final InetAddress HERE = InetAddress.getLoopbackAddress();

    public static void main(String[] args) throws Exception {
        for (boolean before : new boolean[] {false, true}) {
            for (boolean after : new boolean[] {false, true}) {
                for (boolean same : new boolean[] {true, false}) {
                    System.out.println("client, before " + before + ", after " + after + ", to " + (same ? "the same" : "another") + ": "
                            + client(before, after, same));
                }
                System.out.println("server, before " + before + ", after " + after + ": " + server(before, after));
            }
        }
        comesAgain();
    }

    /// In tens of seconds: what is said, whenever that changes.
    static void comesAgain() throws Exception {
        try (ServerSocketChannel server = listens(null, 0)) {
            SocketAddress own = usedBy(server, true);
            long from = System.nanoTime();
            String last = "";
            while (!last.equals("connected")) {
                String now = connects(own, server, true);
                if (!now.equals(last)) {
                    System.out.println((System.nanoTime() - from) / 10_000_000_000L + "0 seconds: " + now);
                }
                last = now;
                Thread.sleep(1000);
            }
        }
    }

    static ServerSocketChannel listens(Boolean reuse, int port) throws Exception {
        ServerSocketChannel s = ServerSocketChannel.open();
        if (reuse != null) {
            s.setOption(StandardSocketOptions.SO_REUSEADDR, reuse);
        }
        return s.bind(new InetSocketAddress(HERE, port));
    }

    /// The port of a client that closed first.
    static SocketAddress usedBy(ServerSocketChannel server, boolean reuse) throws Exception {
        SocketChannel first = SocketChannel.open();
        first.setOption(StandardSocketOptions.SO_REUSEADDR, reuse);
        first.connect(server.getLocalAddress());
        SocketAddress own = first.getLocalAddress();
        SocketChannel other = server.accept();
        first.close();
        other.read(ByteBuffer.allocate(1));
        other.close();
        Thread.sleep(200);
        return own;
    }

    static String connects(SocketAddress from, ServerSocketChannel to, boolean reuse) throws Exception {
        try (SocketChannel next = SocketChannel.open()) {
            next.setOption(StandardSocketOptions.SO_REUSEADDR, reuse);
            try {
                next.bind(from);
            } catch (Exception e) {
                return "bind: " + e;
            }
            try {
                next.connect(to.getLocalAddress());
            } catch (Exception e) {
                return "connect: " + e;
            }
            return "connected";
        }
    }

    static String client(boolean before, boolean after, boolean same) throws Exception {
        try (ServerSocketChannel one = listens(null, 0); ServerSocketChannel two = listens(null, 0)) {
            SocketAddress own = usedBy(one, before);
            return connects(own, same ? one : two, after);
        }
    }

    static String server(boolean before, boolean after) throws Exception {
        ServerSocketChannel server = listens(before, 0);
        int port = ((InetSocketAddress) server.getLocalAddress()).getPort();
        SocketChannel client = SocketChannel.open(server.getLocalAddress());
        SocketChannel accepted = server.accept();
        accepted.close();
        client.read(ByteBuffer.allocate(1));
        client.close();
        server.close();
        Thread.sleep(200);
        try (ServerSocketChannel next = listens(after, port)) {
            return "bound";
        } catch (Exception e) {
            return "bind: " + e;
        }
    }
}
