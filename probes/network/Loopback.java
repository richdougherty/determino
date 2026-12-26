// flags: ; seconds: 300; arguments: udp | unix | ipv6
import java.io.IOException;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/**
 * What UDP, Unix-domain sockets and the two families of addresses do between sockets of one machine: what is kept, dropped, cut, refused,
 * and what an end reads and writes after the other has closed. Each question has ten seconds; one that takes longer "is still waiting".
 */
public class Loopback {
    interface Question {
        Object ask() throws Exception;
    }

    private static final Path HERE = Path.of("");

    public static void main(String[] args) throws Exception {
        switch (args[0]) {
            case "udp" -> udp();
            case "unix" -> unix();
            case "ipv6" -> ipv6();
            default -> throw new IllegalArgumentException(args[0]);
        }
        System.exit(0);
    }

    private static void udp() throws Exception {
        for (int size : new int[] {0, 1, 100, 1000, 1400, 9000, 65507}) {
            say("3000 datagrams of " + size + " bytes to one who doesn't read", () -> {
                DatagramChannel to = udpAt("127.0.0.1");
                DatagramChannel from = DatagramChannel.open();
                int sent = 0;
                String failed = "";
                for (int i = 0; i < 3000 && failed.isEmpty(); i++) {
                    String s = result(() -> from.send(ByteBuffer.allocate(size), to.getLocalAddress()));
                    if (s.equals("" + size)) sent++; else failed = ", then " + s;
                }
                Thread.sleep(200);
                return sent + " sent" + failed + ", " + all(to).size() + " kept, receive buffer " + to.getOption(StandardSocketOptions.SO_RCVBUF);
            });
        }
        say("100 bytes into a buffer of 30", () -> {
            DatagramChannel to = udpAt("127.0.0.1");
            DatagramChannel from = DatagramChannel.open();
            from.send(ByteBuffer.allocate(100), to.getLocalAddress());
            ByteBuffer small = ByteBuffer.allocate(30);
            to.receive(small);
            return small.position() + " bytes, then " + all(to);
        });
        say("65508 bytes", () -> DatagramChannel.open().send(ByteBuffer.allocate(65508), udpAt("127.0.0.1").getLocalAddress()));
        say("500 times: a sends 1, then b sends 2", () -> {
            Map<String, Integer> seen = new TreeMap<>();
            for (int i = 0; i < 500; i++) {
                try (DatagramChannel to = udpAt("127.0.0.1"); DatagramChannel a = DatagramChannel.open(); DatagramChannel b = DatagramChannel.open()) {
                    a.send(number(1), to.getLocalAddress());
                    b.send(number(2), to.getLocalAddress());
                    Thread.sleep(1);
                    seen.merge(all(to).toString(), 1, Integer::sum);
                }
            }
            return seen;
        });
        DatagramChannel closed = udpAt("127.0.0.1");
        SocketAddress nobody = closed.getLocalAddress();
        closed.close();
        say("to a port nobody has, not connected", () -> {
            DatagramChannel c = DatagramChannel.open();
            String s = c.send(number(1), nobody) + ", " + c.send(number(1), nobody);
            Thread.sleep(100);
            return s + ", receive " + all(c);
        });
        for (int gap : new int[] {0, 20}) {
            say("to a port nobody has, connected, " + gap + " ms between", () -> {
                DatagramChannel c = DatagramChannel.open().connect(nobody);
                List<String> s = new ArrayList<>();
                for (int i = 0; i < 5; i++) {
                    s.add(result(() -> c.write(number(1))));
                    Thread.sleep(gap);
                }
                c.configureBlocking(false);
                return s + ", reads " + read(c) + ", " + read(c);
            });
        }
        say("1 from a, 2 from b, connect to b, 3 from a, 4 from b", () -> {
            DatagramChannel to = udpAt("127.0.0.1");
            DatagramChannel a = udpAt("127.0.0.1");
            DatagramChannel b = udpAt("127.0.0.1");
            a.send(number(1), to.getLocalAddress());
            b.send(number(2), to.getLocalAddress());
            Thread.sleep(50);
            to.connect(b.getLocalAddress());
            String s = result(() -> a.send(number(3), to.getLocalAddress()));
            b.send(number(4), to.getLocalAddress());
            Thread.sleep(50);
            return all(to) + " (3 sent: " + s + ")";
        });
        say("two at one port with SO_REUSEADDR and one for any address", () -> {
            DatagramChannel any = reusing("0.0.0.0", 0);
            DatagramChannel first = reusing("127.0.0.1", port(any));
            DatagramChannel second = reusing("127.0.0.1", port(any));
            DatagramChannel from = udpAt("127.0.0.1");
            from.send(number(1), first.getLocalAddress());
            from.send(number(2), first.getLocalAddress());
            Thread.sleep(50);
            String s = "any " + all(any) + ", first " + all(first) + ", second " + all(second);
            first.connect(from.getLocalAddress());
            from.send(number(3), second.getLocalAddress());
            Thread.sleep(50);
            return s + "; first connected to the sender: any " + all(any) + ", first " + all(first) + ", second " + all(second);
        });
    }

    private static void unix() throws Exception {
        say("connect, no such file", () -> SocketChannel.open(name()));
        say("bind where a file is", () -> {
            UnixDomainSocketAddress a = name();
            Files.createFile(a.getPath());
            return listen(a, 0) + ", connect: " + result(() -> SocketChannel.open(a));
        });
        say("written before accept", () -> {
            UnixDomainSocketAddress a = name();
            ServerSocketChannel l = listen(a, 0);
            SocketChannel.open(a).write(ByteBuffer.allocate(5));
            return "accepted reads " + read(l.accept());
        });
        say("the listener closes", () -> {
            UnixDomainSocketAddress a = name();
            ServerSocketChannel l = listen(a, 0);
            SocketChannel c = SocketChannel.open(a);
            SocketChannel s = l.accept();
            l.close();
            return "file there: " + Files.exists(a.getPath()) + ", connect: " + result(() -> SocketChannel.open(a)) + ", bind: " + result(() -> listen(a, 0))
                    + ", the accepted one: written " + result(() -> c.write(ByteBuffer.allocate(3))) + ", read " + read(s);
        });
        say("the listener's file deleted", () -> {
            UnixDomainSocketAddress a = name();
            listen(a, 0);
            Files.delete(a.getPath());
            return "connect: " + result(() -> SocketChannel.open(a)) + ", bind: " + (result(() -> listen(a, 0)).contains("Exception") ? "refused" : "done");
        });
        for (int backlog : new int[] {1, 5}) {
            UnixDomainSocketAddress a = name();
            ServerSocketChannel l = listen(a, backlog);
            List<SocketChannel> made = new ArrayList<>();
            say("backlog " + backlog + ", nobody accepts, connect without blocking", () -> {
                String s;
                do {
                    SocketChannel c = SocketChannel.open(StandardProtocolFamily.UNIX);
                    c.configureBlocking(false);
                    s = result(() -> c.connect(a));
                    made.add(c);
                } while (s.equals("true") && made.size() < 1000);
                return (made.size() - 1) + " connect, the next: " + s;
            });
            for (boolean virtual : new boolean[] {false, true}) {
                say("  the next, blocking, in a " + (virtual ? "virtual" : "platform") + " thread", () -> {
                    FutureTask<String> f = new FutureTask<>(() -> result(() -> SocketChannel.open(a).isConnected()));
                    if (virtual) Thread.startVirtualThread(f); else new Thread(f).start();
                    Thread.sleep(300);
                    String s = f.isDone() ? "" : "waits; after an accept ";
                    l.accept();
                    return s + f.get(5, TimeUnit.SECONDS);
                });
            }
        }
        for (int unread : new int[] {0, 7}) {
            for (boolean writesFirst : new boolean[] {false, true}) {
                say("b writes 10 and closes with " + unread + " unread, a " + (writesFirst ? "writes, then reads" : "reads, then writes"), () -> {
                    SocketChannel[] p = pair();
                    p[1].write(ByteBuffer.allocate(10));
                    if (unread > 0) p[0].write(ByteBuffer.allocate(unread));
                    p[1].close();
                    Thread.sleep(50);
                    String w = writesFirst ? "write " + result(() -> p[0].write(number(1))) + ", " : "";
                    String r = "read " + read(p[0]) + ", " + read(p[0]) + ", " + read(p[0]);
                    return w + r + (writesFirst ? "" : ", write " + result(() -> p[0].write(number(1))));
                });
            }
        }
        say("b shuts its input", () -> {
            SocketChannel[] p = pair();
            p[1].shutdownInput();
            return "a writes: " + result(() -> p[0].write(number(1))) + ", b writes: " + result(() -> p[1].write(number(1))) + ", a reads " + read(p[0]);
        });
        for (int size : new int[] {1, 100, 4096, 65536, 10_000_000}) {
            say("writes of " + size + " to one who doesn't read", () -> {
                SocketChannel[] p = pair();
                p[0].configureBlocking(false);
                p[1].configureBlocking(false);
                long all = 0;
                int calls = 0;
                for (int n; (n = p[0].write(ByteBuffer.allocate(size))) > 0 && all < 100_000_000; calls++) all += n;
                Selector writable = Selector.open();
                p[0].register(writable, SelectionKey.OP_WRITE);
                long read = 0;
                while (writable.selectNow() == 0 && read < all) read += Math.max(0, p[1].read(ByteBuffer.allocate(1000)));
                return calls + " writes, " + all + " bytes; can be written to again after " + read + " read";
            });
        }
        say("ten writes of 100, a read of up to 1000", () -> {
            SocketChannel[] p = pair();
            for (int i = 0; i < 10; i++) p[0].write(ByteBuffer.allocate(100));
            Thread.sleep(50);
            return read(p[1]);
        });
    }

    private static void ipv6() throws Exception {
        say("localhost", () -> Arrays.toString(InetAddress.getAllByName("localhost")) + ", loopback " + InetAddress.getLoopbackAddress());
        for (String from : new String[] {"127.0.0.1", "::1"}) {
            say("a server at any address, a client at " + from, () -> {
                ServerSocket l = new ServerSocket(0);
                new Socket(from, l.getLocalPort());
                Socket s = l.accept();
                return "the server is " + l.getInetAddress() + ", sees " + s.getInetAddress() + ", " + s.getInetAddress().getClass().getSimpleName() + ", at " + s.getLocalAddress();
            });
        }
        String[][] pairs = {{"::", "0.0.0.0"}, {"0.0.0.0", "::"}, {"::", "127.0.0.1"}, {"127.0.0.1", "::"}, {"::", "::1"}, {"::1", "::"}, {"::1", "127.0.0.1"},
                {"::1", "0.0.0.0"}, {"0.0.0.0", "::1"}, {"0.0.0.0", "127.0.0.1"}, {"127.0.0.1", "0.0.0.0"}, {"127.0.0.1", "127.0.0.2"}};
        for (String[] p : pairs) {
            say(p[0] + " listens, then " + p[1] + " at the same port", () -> {
                try (ServerSocket x = new ServerSocket(); ServerSocket y = new ServerSocket()) {
                    x.bind(new InetSocketAddress(p[0], 0));
                    y.bind(new InetSocketAddress(p[1], x.getLocalPort()));
                    StringBuilder s = new StringBuilder("both");
                    for (String to : new String[] {"127.0.0.1", "::1"}) {
                        s.append(", ").append(to).append(" reaches ");
                        String c = result(() -> new Socket(to, x.getLocalPort()).isConnected());
                        x.setSoTimeout(100);
                        y.setSoTimeout(100);
                        s.append(!c.equals("true") ? "none: " + c : result(x::accept).startsWith("Socket[") ? "the first" : result(y::accept).startsWith("Socket[") ? "the second" : "?");
                    }
                    return s;
                }
            });
            say("  the same with UDP", () -> {
                try (DatagramChannel x = udpAt(p[0]); DatagramChannel y = DatagramChannel.open().bind(new InetSocketAddress(p[1], port(x)))) {
                    return "both";
                }
            });
        }
        say("only ::1 listens, 127.0.0.1 asks", () -> new Socket("127.0.0.1", new ServerSocket(0, 5, InetAddress.getByName("::1")).getLocalPort()));
        say("only 127.0.0.1 listens, ::1 asks", () -> new Socket("::1", new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).getLocalPort()));
        say("::ffff:127.0.0.1", () -> InetAddress.getByName("::ffff:127.0.0.1").getClass().getSimpleName());
    }

    private static void say(String what, Question q) throws Exception {
        FutureTask<String> f = new FutureTask<>(() -> result(q));
        Thread t = new Thread(f);
        t.setDaemon(true);
        t.start();
        String s;
        try {
            s = f.get(10, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            s = "is still waiting";
        }
        System.out.println(what + ": " + s);
    }

    private static String result(Question q) {
        try {
            return String.valueOf(q.ask());
        } catch (Exception e) {
            return e.getClass().getSimpleName() + (e.getMessage() == null ? "" : " (" + e.getMessage() + ")");
        }
    }

    private static DatagramChannel udpAt(String address) throws IOException {
        return DatagramChannel.open().bind(new InetSocketAddress(address, 0));
    }

    private static DatagramChannel reusing(String address, int port) throws IOException {
        return DatagramChannel.open().setOption(StandardSocketOptions.SO_REUSEADDR, true).bind(new InetSocketAddress(address, port));
    }

    private static int port(DatagramChannel c) throws IOException {
        return ((InetSocketAddress) c.getLocalAddress()).getPort();
    }

    private static ByteBuffer number(int n) {
        return ByteBuffer.allocate(4).putInt(0, n);
    }

    /** All that is there now: the number in a datagram of four bytes, the length of any other. */
    private static List<Integer> all(DatagramChannel c) throws IOException {
        c.configureBlocking(false);
        List<Integer> all = new ArrayList<>();
        ByteBuffer b = ByteBuffer.allocateDirect(65535);
        while (c.receive(b.clear()) != null) all.add(b.position() == 4 ? b.getInt(0) : b.position());
        return all;
    }

    private static String read(ReadableByteChannel c) {
        return result(() -> c.read(ByteBuffer.allocate(1000)));
    }

    private static UnixDomainSocketAddress name() throws IOException {
        Path dir = Files.createTempDirectory(HERE, "s"); // Here, as the path to a temporary folder may be too long for a socket's name.
        dir.toFile().deleteOnExit();
        Path file = dir.resolve("s");
        file.toFile().deleteOnExit();
        return UnixDomainSocketAddress.of(file);
    }

    private static ServerSocketChannel listen(UnixDomainSocketAddress a, int backlog) throws IOException {
        return ServerSocketChannel.open(StandardProtocolFamily.UNIX).bind(a, backlog);
    }

    private static SocketChannel[] pair() throws IOException {
        UnixDomainSocketAddress a = name();
        try (ServerSocketChannel l = listen(a, 0)) {
            SocketChannel c = SocketChannel.open(a);
            return new SocketChannel[] {c, l.accept()};
        }
    }
}
