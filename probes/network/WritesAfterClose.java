// flags: ; seconds: 240
import java.io.IOException;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.util.*;

/** One end has closed; the other goes on writing a byte at a time, then reads: how many writes work, and what are the exceptions? Then: in which order does a selector give the sockets that are ready? */
public class WritesAfterClose {
    public static void main(String[] args) throws Exception {
        for (boolean channel : new boolean[] {false, true}) {
            for (String way : new String[] {"all read", "a byte unread", "linger 0"}) {
                for (int pause : new int[] {0, 20}) {
                    Map<String, Integer> seen = new TreeMap<>();
                    for (int i = 0; i < 50; i++) {
                        seen.merge(once(channel, way, pause), 1, Integer::sum);
                    }
                    System.out.println((channel ? "SocketChannel" : "Socket") + ", " + way + ", " + pause + " ms between writes: " + seen);
                }
            }
        }
        for (boolean before : new boolean[] {true, false}) {
            Map<String, Integer> seen = new TreeMap<>();
            for (int i = 0; i < 50; i++) {
                seen.merge(order(before), 1, Integer::sum);
            }
            System.out.println("five channels registered as 0 1 2 3 4, bytes sent to 3 1 4 0 2 " + (before ? "before" : "after") + " a first select that found nothing; select with an action gives " + seen);
        }
    }

    static String once(boolean channel, String way, int pause) throws Exception {
        try (ServerSocketChannel s = ServerSocketChannel.open().bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0))) {
            SocketChannel a = SocketChannel.open(s.getLocalAddress());
            Socket plain = null;
            SocketChannel b = s.accept();
            if (!channel) {
                a.close();
                b.close();
                plain = new Socket(s.socket().getInetAddress(), s.socket().getLocalPort());
                b = s.accept();
            }
            if (way.equals("a byte unread")) {
                write(plain, a);
                Thread.sleep(5);
            }
            if (way.equals("linger 0")) {
                b.setOption(StandardSocketOptions.SO_LINGER, 0);
            }
            b.close();
            Thread.sleep(20);
            String said = "";
            int good = 0;
            for (int i = 0; i < 5; i++) {
                try {
                    write(plain, a);
                    good++;
                } catch (IOException e) {
                    said += ", then " + e;
                    break;
                }
                Thread.sleep(pause);
            }
            for (int i = 0; i < 2; i++) {
                try {
                    said += "; read " + (channel ? a.read(ByteBuffer.allocate(5)) : plain.getInputStream().read());
                } catch (IOException e) {
                    said += "; read " + e;
                }
            }
            (channel ? a : plain).close();
            return good + " writes" + said;
        }
    }

    static void write(Socket plain, SocketChannel a) throws IOException {
        if (plain != null) {
            plain.getOutputStream().write(1);
        } else {
            a.write(ByteBuffer.wrap(new byte[1]));
        }
    }

    static String order(boolean selectLater) throws Exception {
        try (ServerSocketChannel s = ServerSocketChannel.open().bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0)); Selector select = Selector.open()) {
            List<SocketChannel> all = new ArrayList<>(), writers = new ArrayList<>();
            for (int i = 0; i < 5; i++) {
                writers.add(SocketChannel.open(s.getLocalAddress()));
                SocketChannel c = s.accept();
                c.configureBlocking(false);
                c.register(select, SelectionKey.OP_READ, i);
                all.add(c);
            }
            if (!selectLater) {
                select.selectNow();
            }
            for (int i : new int[] {3, 1, 4, 0, 2}) {
                writers.get(i).write(ByteBuffer.wrap(new byte[1]));
                Thread.sleep(2);
            }
            StringBuilder got = new StringBuilder();
            for (int i = 0; i < 2; i++) {
                select.select(k -> got.append(k.attachment()), 1000);
                got.append(i == 0 ? ", again " : "");
            }
            for (int i = 0; i < 5; i++) {
                all.get(i).close();
                writers.get(i).close();
            }
            return got.toString();
        }
    }
}
