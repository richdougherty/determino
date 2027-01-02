// flags: ; seconds: 120

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;

/**
 * The port of a connection that this side closed first: who can have it again at once, by SO_REUSEADDR of the one before and
 * of the one after, and which call says no. First for a client's port, then for a server's.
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
    }

    static ServerSocketChannel listens(Boolean reuse, int port) throws Exception {
        ServerSocketChannel s = ServerSocketChannel.open();
        if (reuse != null) {
            s.setOption(StandardSocketOptions.SO_REUSEADDR, reuse);
        }
        return s.bind(new InetSocketAddress(HERE, port));
    }

    static String client(boolean before, boolean after, boolean same) throws Exception {
        try (ServerSocketChannel one = listens(null, 0); ServerSocketChannel two = listens(null, 0)) {
            SocketChannel first = SocketChannel.open();
            first.setOption(StandardSocketOptions.SO_REUSEADDR, before);
            first.connect(one.getLocalAddress());
            SocketAddress own = first.getLocalAddress();
            SocketChannel other = one.accept();
            first.close();
            other.read(ByteBuffer.allocate(1));
            other.close();
            Thread.sleep(200);
            try (SocketChannel next = SocketChannel.open()) {
                next.setOption(StandardSocketOptions.SO_REUSEADDR, after);
                try {
                    next.bind(own);
                } catch (Exception e) {
                    return "bind: " + e;
                }
                try {
                    next.connect((same ? one : two).getLocalAddress());
                } catch (Exception e) {
                    return "connect: " + e;
                }
                return "connected";
            }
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
