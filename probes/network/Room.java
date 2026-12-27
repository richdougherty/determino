// flags: ; seconds: 120
import java.net.*; import java.nio.ByteBuffer; import java.nio.channels.*; import java.util.*;
/** How many datagrams of one size a socket holds while nobody reads: for sizes and receive buffers, and by both families of socket. */
public class Room {
    public static void main(String[] a) throws Exception {
        int[] sizes = {0, 1, 50, 60, 70, 80, 90, 100, 150, 200, 228, 300, 400, 500, 700, 1000, 1400, 1472, 1900, 2048, 3000, 4000, 4096, 5000, 8000, 9000, 9216, 16000, 32000, 65507};
        for (ProtocolFamily family : new ProtocolFamily[] {StandardProtocolFamily.INET, null}) {
            for (int room : new int[] {0, 8192, 65536, 262144, 1048576}) {
                StringBuilder line = new StringBuilder(); int told = 0;
                for (int size : sizes) {
                    if (room == 1048576 && size < 50) continue;
                    try (DatagramChannel in = open(family); DatagramChannel out = open(family)) {
                        if (room != 0) in.setOption(StandardSocketOptions.SO_RCVBUF, room);
                        told = in.getOption(StandardSocketOptions.SO_RCVBUF);
                        if (out.getOption(StandardSocketOptions.SO_SNDBUF) < size) out.setOption(StandardSocketOptions.SO_SNDBUF, 65536);
                        in.bind(new InetSocketAddress("127.0.0.1", 0)); in.configureBlocking(false);
                        SocketAddress to = in.getLocalAddress(); ByteBuffer b = ByteBuffer.allocate(size);
                        int most = Math.min(20000, 4 * told / Math.max(size, 40) + 50), refused = 0; // Four times what the bytes alone would allow.
                        for (int i = 0; i < most; i++) { b.clear(); try { out.send(b, to); } catch (java.io.IOException e) { refused++; } if (i % 100 == 99) Thread.sleep(1); }
                        Thread.sleep(60);
                        int held = 0; ByteBuffer r = ByteBuffer.allocate(65536);
                        while (in.receive(r) != null) { held++; r.clear(); }
                        line.append("  ").append(size).append(": ").append(held).append(held == most ? " (all)" : "").append(refused > 0 ? " (" + refused + " sends threw)" : "");
                    }
                }
                System.out.println((family == null ? "either family" : "IPv4 only") + ", receive buffer " + (room == 0 ? "as it is" : room) + ", told " + told + ":" + line);
            }
        }
        mixed();
    }

    static DatagramChannel open(ProtocolFamily f) throws Exception { return f == null ? DatagramChannel.open() : DatagramChannel.open(f); }

    /** Full of large ones: does a small one still go in? Then two are read, and it is tried again. */
    static void mixed() throws Exception {
        try (DatagramChannel in = open(null); DatagramChannel out = open(null)) {
            in.setOption(StandardSocketOptions.SO_RCVBUF, 65536).bind(new InetSocketAddress("127.0.0.1", 0)); in.configureBlocking(false);
            for (int i = 0; i < 100; i++) out.send(ByteBuffer.allocate(5000), in.getLocalAddress());
            for (int i = 0; i < 100; i++) out.send(ByteBuffer.allocate(10), in.getLocalAddress());
            Thread.sleep(60);
            Map<Integer, Integer> held = new TreeMap<>(); ByteBuffer r = ByteBuffer.allocate(65536);
            while (in.receive(r) != null) { held.merge(r.position(), 1, Integer::sum); r.clear(); }
            System.out.println("100 of 5000, then 100 of 10, into 65536: held (size=how many) " + held);
        }
    }
}
