package probe.net;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;

/** Socket channels, to "localhost" by name: a read that waits, and one on a channel set not to wait, which finds nothing. */
public class Channels {
    public static Object run() throws Exception {
        InetAddress local = InetAddress.getByName("localhost");
        try (ServerSocketChannel server = ServerSocketChannel.open()) {
            server.bind(new InetSocketAddress(local, 7004));
            try (SocketChannel c = SocketChannel.open(new InetSocketAddress(local, 7004)); SocketChannel s = server.accept()) {
                c.write(ByteBuffer.wrap("ping".getBytes()));
                ByteBuffer b = ByteBuffer.allocate(4);
                while (b.hasRemaining()) {
                    s.read(b);
                }
                s.configureBlocking(false);
                int nothing = s.read(ByteBuffer.allocate(4));
                String unknown;
                try {
                    unknown = InetAddress.getByName("example.com").toString();
                } catch (java.net.UnknownHostException e) {
                    unknown = "unknown host " + e.getMessage();
                }
                return local + " " + new String(b.array()) + " " + nothing + " " + unknown;
            }
        }
    }
}
