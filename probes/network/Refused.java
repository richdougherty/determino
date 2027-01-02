// flags: ; seconds: 400

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.StandardSocketOptions;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.SocketChannel;

/**
 * How long it takes until a connection to a port where nobody listens is refused, by a blocking call, with a time limit, and by a
 * channel that doesn't block; whether it succeeds where somebody begins to listen meanwhile; and how soon a port that was closed
 * can connect to the same place again.
 */
public class Refused {
    public static void main(String[] args) throws Exception {
        for (String host : new String[] {"127.0.0.1", "::1"}) {
            InetAddress a = InetAddress.getByName(host);
            for (int limit : new int[] {0, 0, 300, 700, 5000}) {
                say(host + ", a limit of " + limit, () -> {
                    try (Socket s = new Socket()) {
                        s.connect(new InetSocketAddress(a, free(a)), limit);
                    }
                });
            }
            for (int late : new int[] {200, 700, 1300, 1800}) {
                int port = free(a);
                Thread listens = new Thread(() -> {
                    try {
                        Thread.sleep(late);
                        try (ServerSocket server = new ServerSocket()) {
                            server.bind(new InetSocketAddress(a, port));
                            Thread.sleep(4000);
                        }
                    } catch (Exception e) {
                        System.out.println("the listener: " + e);
                    }
                });
                listens.start();
                say(host + ", somebody listens after " + late, () -> {
                    try (Socket s = new Socket()) {
                        s.connect(new InetSocketAddress(a, port));
                    }
                });
                listens.join();
            }
            say(host + ", a channel that doesn't block", () -> {
                try (Selector selector = Selector.open(); SocketChannel c = SocketChannel.open()) {
                    c.configureBlocking(false);
                    c.register(selector, SelectionKey.OP_CONNECT);
                    long from = System.nanoTime();
                    if (!c.connect(new InetSocketAddress(a, free(a)))) {
                        System.out.println("  connect gave false after " + since(from));
                        while (selector.select(10_000) == 0) {
                            System.out.println("  nothing yet after " + since(from));
                        }
                        c.finishConnect();
                    }
                }
            });
        }
        rests();
    }

    /** A port that closed first connects to the same place again, tried each second. */
    private static void rests() throws Exception {
        InetAddress a = InetAddress.getByName("127.0.0.1");
        try (ServerSocket server = new ServerSocket(0, 50, a)) {
            InetSocketAddress own;
            try (Socket s = new Socket(a, server.getLocalPort()); Socket other = server.accept()) {
                own = (InetSocketAddress) s.getLocalSocketAddress();
                s.close();
                other.getInputStream().read();
            }
            long from = System.nanoTime();
            String last = "";
            while (since(from) < 250_000) {
                String now;
                try (SocketChannel c = SocketChannel.open()) {
                    c.setOption(StandardSocketOptions.SO_REUSEADDR, true);
                    c.bind(own);
                    c.connect(server.getLocalSocketAddress());
                    now = "connected";
                } catch (Exception e) {
                    now = e.toString();
                }
                if (!now.equals(last)) {
                    System.out.println("the same port again after " + since(from) + " ms: " + now);
                }
                if (now.equals("connected")) {
                    return;
                }
                last = now;
                Thread.sleep(1000);
            }
            System.out.println("not within " + since(from) + " ms");
        }
    }

    interface Does {
        void run() throws Exception;
    }

    private static void say(String what, Does does) {
        long from = System.nanoTime();
        String end = "connected";
        try {
            does.run();
        } catch (Exception e) {
            end = e.toString();
        }
        System.out.println(what + ": after " + since(from) + " ms: " + end);
    }

    private static int free(InetAddress a) throws Exception {
        try (ServerSocket s = new ServerSocket(0, 1, a)) {
            return s.getLocalPort();
        }
    }

    private static long since(long from) {
        return (System.nanoTime() - from) / 1_000_000;
    }
}
