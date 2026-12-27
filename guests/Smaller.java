import java.net.*;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.nio.file.*;

/** How much is kept for a reader who doesn't read, by the room that the program asked for. */
public class Smaller {
    /** So many bytes go into a channel that nobody reads, and so many with the first write. */
    static long[] fits(SocketChannel c, int length) throws Exception {
        c.configureBlocking(false);
        long all = 0, first = -1;
        // What has gone to the other end leaves room again.
        for (int i = 0; i < 3; i++) {
            int n;
            while ((n = c.write(ByteBuffer.allocate(length))) > 0) {
                all += n;
                first = first < 0 ? n : first;
                i = 0;
            }
            Thread.sleep(20);
        }
        return new long[] {all, first};
    }

    static int datagrams(int room, int length) throws Exception {
        InetAddress here = InetAddress.getLoopbackAddress();
        try (var in = DatagramChannel.open(StandardProtocolFamily.INET); var out = DatagramChannel.open(StandardProtocolFamily.INET)) {
            in.setOption(StandardSocketOptions.SO_RCVBUF, room).bind(new InetSocketAddress(here, 0));
            for (int i = 0; i < 100; i++) {
                out.send(ByteBuffer.allocate(length), in.getLocalAddress());
            }
            // They are there by then.
            Thread.sleep(20);
            in.configureBlocking(false);
            int n = 0;
            while (in.receive(ByteBuffer.allocate(1)) != null) {
                n++;
            }
            return n;
        }
    }

    public static void main(String[] args) throws Exception {
        for (int room : new int[] {1, 4096, 16384}) {
            for (int length : new int[] {1, 1000, 5000}) {
                System.out.println("datagrams of " + length + " in " + room + ": " + datagrams(room, length));
            }
        }
        Path p = Path.of("/tmp/smaller");
        try (var s = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
            s.bind(UnixDomainSocketAddress.of(p));
            for (int room : new int[] {1, 4096, 16384}) {
                for (int length : new int[] {100, 1000, 100_000}) {
                    try (var c = SocketChannel.open(StandardProtocolFamily.UNIX)) {
                        c.setOption(StandardSocketOptions.SO_SNDBUF, room).connect(s.getLocalAddress());
                        try (var other = s.accept()) {
                            long[] n = fits(c, length);
                            System.out.println("by a path, pieces of " + length + " in " + room + ": " + n[0] + " " + n[1]);
                        }
                    }
                }
            }
        }
        Files.delete(p);
        InetSocketAddress any = new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);
        for (int room : new int[] {4096, 65536}) {
            try (var s = ServerSocketChannel.open(); var c = SocketChannel.open()) {
                s.setOption(StandardSocketOptions.SO_RCVBUF, room).bind(any);
                c.setOption(StandardSocketOptions.SO_SNDBUF, room).connect(s.getLocalAddress());
                try (var other = s.accept()) {
                    long[] n = fits(c, 1000);
                    System.out.println("of " + room + " and " + room + " at least, and less than twice more: "
                        + (n[0] >= 2 * room && n[0] < 6 * room));
                }
            }
        }
        // A new one with no word of it has room for all this.
        try (var s = ServerSocketChannel.open().bind(any); var c = SocketChannel.open(s.getLocalAddress())) {
            try (var other = s.accept()) {
                System.out.println("not asked for: " + (fits(c, 100_000)[0] > 1_000_000));
            }
        }
    }
}
