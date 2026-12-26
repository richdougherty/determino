import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/** The network of `java.net` and `java.nio`, within one machine. */
public class Sockets {
    interface Part {
        void run() throws Exception;
    }

    static void part(String name, Part p) {
        System.out.println("-- " + name);
        try {
            p.run();
        } catch (Throwable e) {
            System.out.println("failed: " + e);
        }
    }

    static void fails(String what, Part p) {
        try {
            p.run();
            System.out.println(what + ": fine");
        } catch (Throwable e) {
            System.out.println(what + ": " + e);
        }
    }

    static Thread start(Part p) {
        Thread t = new Thread(() -> {
            try {
                p.run();
            } catch (Throwable e) {
                System.out.println("a thread failed: " + e);
            }
        });
        t.start();
        return t;
    }

    static final InetAddress HERE = InetAddress.getLoopbackAddress();

    static ByteBuffer bytes(String s) {
        return ByteBuffer.wrap(s.getBytes(StandardCharsets.UTF_8));
    }

    static String text(ByteBuffer b) {
        b.flip();
        return StandardCharsets.UTF_8.decode(b).toString();
    }

    static void streams() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 5, HERE)) {
            Thread t = start(() -> {
                try (Socket s = server.accept()) {
                    System.out.println("came from " + s.getInetAddress() + " to " + s.getLocalAddress());
                    BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream()));
                    PrintWriter out = new PrintWriter(s.getOutputStream(), true);
                    for (String line; (line = in.readLine()) != null; ) {
                        out.println("you said " + line);
                    }
                    out.print("bye");
                    out.flush();
                }
            });
            try (Socket s = new Socket(HERE, server.getLocalPort())) {
                PrintWriter out = new PrintWriter(s.getOutputStream(), true);
                BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream()));
                out.println("one");
                System.out.println(in.readLine());
                System.out.println(s.isConnected() + " " + s.isBound() + " " + (s.getPort() == server.getLocalPort()));
                out.println("two");
                System.out.println(in.readLine());
                s.shutdownOutput();
                System.out.println(in.readLine() + " " + in.readLine());
                fails("write after shutdown", () -> s.getOutputStream().write(1));
            }
            t.join();
        }
    }

    static void options() throws Exception {
        try (Socket s = new Socket(); ServerSocket l = new ServerSocket(); DatagramSocket d = new DatagramSocket()) {
            System.out.println("linger " + s.getSoLinger() + ", no delay " + s.getTcpNoDelay() + ", alive "
                    + s.getKeepAlive() + ", reuse " + s.getReuseAddress() + " " + l.getReuseAddress() + ", timeout "
                    + s.getSoTimeout() + ", class " + s.getTrafficClass() + ", urgent " + s.getOOBInline());
            s.setTcpNoDelay(true);
            s.setKeepAlive(true);
            s.setSoLinger(true, 7);
            s.setTrafficClass(0x10);
            System.out.println("linger " + s.getSoLinger() + ", no delay " + s.getTcpNoDelay() + ", alive "
                    + s.getKeepAlive() + ", class " + s.getTrafficClass());
            s.setSoLinger(false, 0);
            System.out.println("linger " + s.getSoLinger());
            s.setReceiveBufferSize(10_000);
            s.setSendBufferSize(20_000);
            System.out.println("buffers " + s.getReceiveBufferSize() + " " + s.getSendBufferSize());
            System.out.println("datagrams: broadcast " + d.getBroadcast() + ", reuse " + d.getReuseAddress());
            System.out.println(new TreeSet<>(s.supportedOptions().stream().map(SocketOption::name).toList()));
        }
    }

    static void refusals() throws Exception {
        int port;
        try (ServerSocket server = new ServerSocket(0, 5, HERE)) {
            port = server.getLocalPort();
            fails("bind again", () -> new ServerSocket(server.getLocalPort(), 5, HERE).close());
            server.setSoTimeout(20);
            fails("accept", server::accept);
            fails("bind elsewhere", () -> new ServerSocket(0, 5, InetAddress.getByName("192.0.2.1")).close());
        }
        fails("connect", () -> new Socket(HERE, port).close());
        fails("connect with time", () -> new Socket().connect(new InetSocketAddress(HERE, port), 100));
        fails("connect a channel", () -> SocketChannel.open(new InetSocketAddress(HERE, port)));
        fails("connect later", () -> {
            try (SocketChannel c = SocketChannel.open()) {
                c.configureBlocking(false);
                c.connect(new InetSocketAddress(HERE, port));
                Selector sel = Selector.open();
                c.register(sel, SelectionKey.OP_CONNECT);
                System.out.println("ready " + sel.select());
                c.finishConnect();
            }
        });
        fails("read unconnected", () -> new Socket().getInputStream());
        fails("a name", () -> InetAddress.getByName("nobody.invalid"));
        fails("connect to a name", () -> new Socket("nobody.invalid", 80));
    }

    static void closing() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 5, HERE)) {
            Thread t = start(() -> fails("accept, and closed", server::accept));
            while (t.getState() == Thread.State.NEW) {
                Thread.yield();
            }
            Thread.sleep(20);
            server.close();
            t.join();
        }
        try (ServerSocket server = new ServerSocket(0, 5, HERE)) {
            Socket c = new Socket(HERE, server.getLocalPort());
            Socket s = server.accept();
            Thread t = start(() -> fails("read, and closed", () -> c.getInputStream().read()));
            Thread.sleep(20);
            c.close();
            t.join();
            System.out.println("the other reads " + s.getInputStream().read());
            s.close();

            Socket c2 = new Socket(HERE, server.getLocalPort());
            Socket s2 = server.accept();
            c2.setSoTimeout(10);
            fails("read with time", () -> c2.getInputStream().read());
            s2.setSoLinger(true, 0);
            s2.close();
            Thread.sleep(20);
            fails("read after reset", () -> c2.getInputStream().read());
            fails("write after reset", () -> c2.getOutputStream().write(1));
            c2.close();

            SocketChannel c3 = SocketChannel.open(server.getLocalSocketAddress());
            Socket s3 = server.accept();
            Thread t3 = start(() -> fails("a channel, and interrupted", () -> c3.read(ByteBuffer.allocate(9))));
            Thread.sleep(20);
            t3.interrupt();
            t3.join();
            System.out.println("open " + c3.isOpen());
            s3.close();

            SocketChannel c4 = SocketChannel.open(server.getLocalSocketAddress());
            Socket s4 = server.accept();
            Thread t4 = start(() -> fails("a channel, and closed", () -> c4.read(ByteBuffer.allocate(9))));
            Thread.sleep(20);
            c4.close();
            t4.join();
            s4.close();
        }
    }

    static void channels() throws Exception {
        try (ServerSocketChannel server = ServerSocketChannel.open().bind(new InetSocketAddress(HERE, 0))) {
            SocketChannel c = SocketChannel.open(server.getLocalAddress());
            SocketChannel s = server.accept();
            System.out.println("wrote " + c.write(new ByteBuffer[] {bytes("ab"), bytes("cde"), bytes("f")}));
            ByteBuffer[] in = {ByteBuffer.allocate(4), ByteBuffer.allocateDirect(9)};
            System.out.println("read " + s.read(in) + " " + text(in[0]) + " " + text(in[1]));
            s.configureBlocking(false);
            System.out.println("nothing " + s.read(ByteBuffer.allocate(1)));
            c.shutdownOutput();
            ByteBuffer one = ByteBuffer.allocate(1);
            int n;
            while ((n = s.read(one)) == 0) {
                Thread.onSpinWait();
            }
            System.out.println("the end " + n);
            c.close();
            s.close();
            server.configureBlocking(false);
            System.out.println("nobody " + server.accept());
        }
        ServerSocketChannel server = ServerSocketChannel.open();
        fails("accept unbound", server::accept);
        server.close();
        fails("accept closed", server::accept);
    }

    /** One thread with a selector for all, and clients that write in two halves. */
    static void selector() throws Exception {
        Selector sel = Selector.open();
        ServerSocketChannel server = ServerSocketChannel.open().bind(new InetSocketAddress(HERE, 0));
        server.configureBlocking(false);
        server.register(sel, SelectionKey.OP_ACCEPT);
        SocketAddress at = server.getLocalAddress();
        System.out.println("now " + sel.selectNow() + ", in time " + sel.select(5));
        List<Thread> clients = new ArrayList<>();
        ConcurrentSkipListSet<String> heard = new ConcurrentSkipListSet<>();
        for (String who : List.of("ann", "bob", "cat")) {
            clients.add(start(() -> {
                try (SocketChannel c = SocketChannel.open(at)) {
                    c.write(bytes("I am "));
                    c.write(bytes(who + "\n"));
                    ByteBuffer b = ByteBuffer.allocate(100);
                    while (c.read(b) >= 0) {
                    }
                    heard.add(text(b));
                }
            }));
        }
        int gone = 0;
        while (gone < 3) {
            sel.select();
            for (Iterator<SelectionKey> i = sel.selectedKeys().iterator(); i.hasNext(); ) {
                SelectionKey k = i.next();
                i.remove();
                if (k.isAcceptable()) {
                    SocketChannel c = server.accept();
                    if (c != null) {
                        c.configureBlocking(false);
                        c.register(sel, SelectionKey.OP_READ, ByteBuffer.allocate(100));
                    }
                } else if (k.isReadable()) {
                    ByteBuffer b = (ByteBuffer) k.attachment();
                    ((SocketChannel) k.channel()).read(b);
                    if (b.get(b.position() - 1) == '\n') {
                        k.attach(bytes("hello, " + text(b).strip()));
                        k.interestOps(SelectionKey.OP_WRITE);
                    }
                } else if (k.isWritable()) {
                    ((SocketChannel) k.channel()).write((ByteBuffer) k.attachment());
                    k.channel().close();
                    gone++;
                }
            }
        }
        for (Thread t : clients) {
            t.join();
        }
        System.out.println(heard);
        Thread t = start(() -> System.out.println("woken " + sel.select()));
        Thread.sleep(20);
        sel.wakeup();
        t.join();
        System.out.println("keys " + sel.keys().size());
        sel.close();
        server.close();
    }

    static void datagrams() throws Exception {
        try (DatagramSocket a = new DatagramSocket(0, HERE); DatagramSocket b = new DatagramSocket(0, HERE)) {
            byte[] hi = "hi there".getBytes();
            a.send(new DatagramPacket(hi, hi.length, b.getLocalSocketAddress()));
            DatagramPacket p = new DatagramPacket(new byte[4], 4);
            b.receive(p);
            System.out.println(new String(p.getData(), 0, p.getLength()) + " " + (p.getPort() == a.getLocalPort()));
            b.setSoTimeout(10);
            fails("receive", () -> b.receive(p));
            fails("too long", () -> a.send(new DatagramPacket(new byte[65508], 65508, b.getLocalSocketAddress())));
        }
        DatagramChannel gone = DatagramChannel.open().bind(new InetSocketAddress(HERE, 0));
        SocketAddress there = gone.getLocalAddress();
        gone.close();
        try (DatagramChannel c = DatagramChannel.open(); DatagramChannel d = DatagramChannel.open()) {
            c.connect(there);
            System.out.println("sent " + c.write(bytes("abc")));
            fails("nobody there", () -> c.read(ByteBuffer.allocate(9)));
            c.disconnect();
            d.bind(new InetSocketAddress(HERE, 0));
            System.out.println("sent " + c.send(bytes("xyz"), d.getLocalAddress()));
            ByteBuffer in = ByteBuffer.allocateDirect(10);
            SocketAddress from = d.receive(in);
            System.out.println(text(in) + " " + (((InetSocketAddress) from).getPort()
                    == ((InetSocketAddress) c.getLocalAddress()).getPort()));
            d.configureBlocking(false);
            System.out.println("nothing " + d.receive(in));
        }
    }

    static void pipes() throws Exception {
        Pipe p = Pipe.open();
        System.out.println("wrote " + p.sink().write(bytes("through a pipe")));
        ByteBuffer b = ByteBuffer.allocate(7);
        System.out.println("read " + p.source().read(b) + " " + text(b));
        p.sink().close();
        b.clear();
        System.out.println("read " + p.source().read(b) + " " + text(b) + " " + p.source().read(b.clear()));
        p.source().close();
        Pipe q = Pipe.open();
        q.source().close();
        fails("nobody reads", () -> q.sink().write(bytes("x")));
        Pipe r = Pipe.open();
        r.sink().configureBlocking(false);
        int all = 0;
        for (int n; (n = r.sink().write(ByteBuffer.allocate(5000))) > 0; ) {
            all += n;
        }
        System.out.println("a pipe holds " + all);
    }

    static void paths() throws Exception {
        Path at = Path.of("/tmp/sockets-guest");
        Files.deleteIfExists(at);
        UnixDomainSocketAddress a = UnixDomainSocketAddress.of(at);
        try (ServerSocketChannel server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
            server.bind(a);
            System.out.println("at " + server.getLocalAddress() + " " + Files.exists(at));
            fails("bind again", () -> ServerSocketChannel.open(StandardProtocolFamily.UNIX).bind(a));
            try (SocketChannel c = SocketChannel.open(a); SocketChannel s = server.accept()) {
                System.out.println("from [" + s.getRemoteAddress() + "] to " + c.getRemoteAddress());
                c.write(bytes("by a path"));
                ByteBuffer b = ByteBuffer.allocate(20);
                System.out.println("read " + s.read(b) + " " + text(b));
                s.close();
                System.out.println("read " + c.read(b.clear()));
                fails("write", () -> c.write(bytes("x")));
            }
        }
        fails("nobody listens", () -> SocketChannel.open(a));
        Files.delete(at);
        fails("nothing there", () -> SocketChannel.open(a));
    }

    static void names() throws Exception {
        System.out.println(InetAddress.getByName("localhost"));
        System.out.println(InetAddress.getByName("127.0.0.1").getHostName());
        NetworkInterface lo = NetworkInterface.getByInetAddress(HERE);
        System.out.println(lo + " " + lo.isLoopback() + " " + lo.isUp() + " " + lo.getMTU() + " "
                + NetworkInterface.getByIndex(lo.getIndex()).getName());
        System.out.println(NetworkInterface.getByName(lo.getName()).getName() + " "
                + NetworkInterface.getByName("none") + " " + Arrays.toString(lo.getHardwareAddress()));
    }

    /** Virtual threads: they leave their carriers while they wait for the network. */
    static void virtuals() throws Exception {
        ConcurrentSkipListSet<String> all = new ConcurrentSkipListSet<>();
        try (ServerSocket server = new ServerSocket(0, 50, HERE);
                ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            pool.submit(() -> {
                for (int i = 0; i < 4; i++) {
                    Socket s = server.accept();
                    Thread.startVirtualThread(() -> {
                        try (s) {
                            int b = s.getInputStream().read();
                            s.getOutputStream().write(b + 1);
                        } catch (IOException e) {
                            System.out.println("failed: " + e);
                        }
                    });
                }
                return null;
            });
            for (int i = 0; i < 4; i++) {
                int n = 10 * i;
                pool.submit(() -> {
                    try (Socket s = new Socket(HERE, server.getLocalPort())) {
                        s.getOutputStream().write(n);
                        all.add(n + " gives " + s.getInputStream().read());
                    }
                    return null;
                });
            }
        }
        System.out.println(all);
    }

    /** More than fits: the writer waits until the reader has made room. */
    static void much() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 5, HERE)) {
            byte[] all = new byte[5_000_000];
            for (int i = 0; i < all.length; i += 4096) {
                all[i] = (byte) (i / 4096);
            }
            Thread t = start(() -> {
                try (Socket s = new Socket(HERE, server.getLocalPort())) {
                    s.getOutputStream().write(all);
                }
            });
            try (Socket s = server.accept()) {
                byte[] got = s.getInputStream().readAllBytes();
                System.out.println(got.length + " " + Arrays.equals(got, all));
            }
            t.join();
        }
    }

    public static void main(String[] args) throws Exception {
        Map<String, Part> parts = new LinkedHashMap<>();
        parts.put("streams", Sockets::streams);
        parts.put("options", Sockets::options);
        parts.put("refusals", Sockets::refusals);
        parts.put("closing", Sockets::closing);
        parts.put("channels", Sockets::channels);
        parts.put("selector", Sockets::selector);
        parts.put("datagrams", Sockets::datagrams);
        parts.put("pipes", Sockets::pipes);
        parts.put("paths", Sockets::paths);
        parts.put("names", Sockets::names);
        parts.put("virtuals", Sockets::virtuals);
        if (args.length > 0) {
            parts.put("much", Sockets::much);
            parts.keySet().retainAll(List.of(args));
        }
        parts.forEach(Sockets::part);
    }
}
