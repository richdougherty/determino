package examples.jdk;

import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

/** The socket stand-ins' contracts: each probe prints a compact verdict, the same on a JVM and in the sandbox. */
public class SocketContracts {
    interface C { Object call() throws Exception; }

    interface V { void run() throws Exception; }

    static String r(V c) throws Exception {
        try {
            c.run();
            return "ok";
        } catch (Throwable t) {
            return "!" + t.getClass().getSimpleName();
        }
    }

    /** A value of the wrong kind for an option, as reflection or raw types could give: refused at run time. */
    @SuppressWarnings({"rawtypes", "unchecked"})
    static String wrongType(SocketChannel c) {
        try {
            c.setOption((SocketOption) StandardSocketOptions.SO_RCVBUF, "big");
            return "ok";
        } catch (Throwable t) {
            return "!" + t.getClass().getSimpleName();
        }
    }

    static String r(C c) throws Exception {
        try {
            Object o = c.call();
            return o == null ? "null" : String.valueOf(o);
        } catch (Throwable t) {
            return "!" + t.getClass().getSimpleName();
        }
    }

    static ServerSocketChannel listener() throws Exception {
        ServerSocketChannel ss = ServerSocketChannel.open().bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
        ss.configureBlocking(true);
        return ss;
    }

    @SuppressWarnings("unchecked")
    public static void main(String[] a) throws Exception {
        switch (a[0]) {
            case "socket.closed" -> {
                Socket s = new Socket(); s.close();
                System.out.println("closed=" + r(() -> s.getInputStream().read()) + "|" + r(() -> s.getOutputStream().write(1)) + "|" + r(() -> s.getPort()) + "|" + r(s::isClosed) + "|" + r(() -> { s.close(); return "again"; }) + "|" + r(() -> s.connect(new InetSocketAddress("localhost", 1), 10)) + "|" + r(() -> s.setSoTimeout(5)) + "|" + r(() -> s.getSoTimeout()) + "|" + r(() -> s.shutdownInput()) + "|" + r(() -> s.getInetAddress()) + "|" + r(() -> s.getRemoteSocketAddress()) + "|" + r(() -> s.getChannel()));
            }
            case "socket.unconnected" -> {
                Socket s = new Socket();
                System.out.println("unconnected=" + r(() -> s.getInputStream()) + "|" + r(() -> s.getOutputStream()) + "|" + r(() -> s.getPort()) + "|" + r(() -> s.getInetAddress()) + "|" + r(() -> s.getLocalPort()) + "|" + r(() -> s.shutdownInput()) + "|" + r(() -> s.getInputStream().read()) + "|" + r(() -> s.sendUrgentData(1)) + "|" + r(() -> s.setSoLinger(true, 1)) + "|" + r(() -> s.setSoLinger(true, -1)) + "|" + r(() -> s.setReceiveBufferSize(0)) + "|" + r(() -> s.setSoTimeout(-1)) + "|" + r(() -> s.setTrafficClass(256)) + "|" + r(() -> s.getTrafficClass()));
            }
            case "socket.streams" -> {
                try (ServerSocket ss = new ServerSocket(0)) {
                    Socket c = new Socket("localhost", ss.getLocalPort());
                    Socket accepted = ss.accept();
                    OutputStream out = c.getOutputStream();
                    out.write("abc".getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                    InputStream in = accepted.getInputStream();
                    int a1 = in.read();
                    int avail = in.available();
                    c.shutdownOutput();
                    int rest = in.read(new byte[8]);
                    accepted.shutdownOutput();
                    int eof = c.getInputStream().read();
                    System.out.println("streams=" + (char) a1 + "|" + (avail >= 2) + "|" + rest + "|" + eof + "|" + r(() -> c.getOutputStream().write(1)) + "|" + r(() -> c.shutdownOutput()) + "|" + c.isInputShutdown() + "|" + c.isOutputShutdown() + "|" + r(accepted::close) + "|" + r(() -> accepted.getInputStream().read()));
                }
            }
            case "serverSocket.closed" -> {
                ServerSocket ss = new ServerSocket(0);
                ss.close();
                System.out.println("closed=" + r(() -> ss.accept()) + "|" + r(() -> ss.getLocalPort()) + "|" + r(ss::isClosed) + "|" + r(() -> ss.close()) + "|" + r(() -> ss.bind(new InetSocketAddress(0))) + "|" + r(() -> ss.setSoTimeout(5)) + "|" + r(ss::getChannel));
            }
            case "serverSocket.timeout" -> {
                try (ServerSocket ss = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
                    ss.setSoTimeout(30);
                    long t = System.nanoTime();
                    String verdict = r(ss::accept);
                    long ms = (System.nanoTime() - t) / 1_000_000;
                    ss.setSoTimeout(0);
                    System.out.println("timeout=" + verdict + "@" + (ms >= 25 && ms < 1000) + "|" + ss.getSoTimeout());
                }
            }
            case "serverSocket.bad" -> {
                try (ServerSocket ss = new ServerSocket(0)) {
                    int port = ss.getLocalPort();
                    System.out.println("bad=" + r(() -> { new ServerSocket(port).close(); return "bound"; }) + "|" + r(() -> new ServerSocket(-1)) + "|" + r(() -> new ServerSocket(70000)) + "|" + r(() -> ss.setReceiveBufferSize(0)) + "|" + r(() -> ss.setSoTimeout(-2)) + "|" + r(() -> new ServerSocket(0, 0)) + "|" + r(() -> new ServerSocket(0, 5, InetAddress.getByName("127.0.0.2"))));
                }
            }
            case "datagram.contract" -> {
                try (DatagramSocket d = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
                    d.setSoTimeout(30);
                    long t = System.nanoTime();
                    String verdict = r(() -> d.receive(new DatagramPacket(new byte[1], 1)));
                    long ms = (System.nanoTime() - t) / 1_000_000;
                    d.close();
                    System.out.println("datagram=" + verdict + "@" + (ms >= 25 && ms < 1000) + "|" + r(() -> d.receive(new DatagramPacket(new byte[1], 1))) + "|" + r(() -> d.send(new DatagramPacket(new byte[1], 1, InetAddress.getLoopbackAddress(), 7))) + "|" + r(() -> new DatagramSocket(70000)) + "|" + r(() -> d.getSoTimeout()) + "|" + r(() -> new DatagramSocket(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0)).close()) + "|" + r(() -> new DatagramSocket(0).connect(InetAddress.getLoopbackAddress(), 9)) + "|" + r(() -> new DatagramSocket(0).getChannel()));
                }
            }
            case "socketChannel.nonblocking" -> {
                try (ServerSocketChannel ss = listener(); SocketChannel c = SocketChannel.open(new InetSocketAddress(InetAddress.getLoopbackAddress(), ss.socket().getLocalPort()))) {
                    SocketChannel accepted = ss.accept();
                    c.configureBlocking(false);
                    ByteBuffer buf = ByteBuffer.allocate(4);
                    int read0 = c.read(buf);
                    int wrote = accepted.write(ByteBuffer.wrap(new byte[] {1, 2}));
                    int read1 = c.read(buf);
                    int writeNothing = accepted.write(ByteBuffer.allocate(0));
                    System.out.println("nb=" + read0 + "|" + wrote + "|" + read1 + "|" + writeNothing + "|" + c.isBlocking() + "|" + accepted.isBlocking());
                }
            }
            case "socket.edges" -> {
                // As the JDK's: a null address, a negative timeout and an address of another kind are refused before
                // anything connects; the local address of an unbound socket is the wildcard; the input stream of a
                // socket whose input is shut down says so, at the getter already.
                Socket s = new Socket();
                String out = r(() -> s.connect(null)) + "|" + r(() -> s.connect(new InetSocketAddress("h", 1), -1)) + "|"
                        + r(() -> s.connect(new SocketAddress() {
                            @Override
                            public String toString() {
                                return "elsewhere";
                            }
                        })) + "|" + (s.getLocalAddress().isAnyLocalAddress()) + "|" + s.getLocalPort();
                ServerSocketChannel listener = listener();
                String bind = r(() -> ServerSocketChannel.open().bind(new SocketAddress() {
                    @Override
                    public String toString() {
                        return "nowhere";
                    }
                }));
                try (Socket c = new Socket("localhost", listener.socket().getLocalPort()); Socket accepted = listener.accept().socket()) {
                    c.shutdownInput();
                    out += "|" + r(() -> c.getInputStream()) + "|" + r(() -> c.shutdownInput());
                }
                listener.close();
                System.out.println("edges=" + out + "|" + bind);
            }
            case "channels.options" -> {
                // As the JDK's channels: an unsupported option is refused by name, a value of the wrong kind too,
                // one never set reads back as the JDK's default, and a closed channel refuses both.
                SocketChannel sc = SocketChannel.open();
                ServerSocketChannel ssc = ServerSocketChannel.open();
                DatagramChannel dc = DatagramChannel.open();
                String out = r(() -> sc.setOption(StandardSocketOptions.IP_MULTICAST_TTL, 1)) + "|"
                        + r(() -> ssc.setOption(StandardSocketOptions.SO_KEEPALIVE, true)) + "|"
                        + r(() -> dc.setOption(StandardSocketOptions.SO_KEEPALIVE, true)) + "|"
                        + wrongType(sc) + "|"
                        + sc.getOption(StandardSocketOptions.SO_RCVBUF) + "|"
                        + sc.getOption(StandardSocketOptions.SO_KEEPALIVE) + "|"
                        + sc.setOption(StandardSocketOptions.SO_RCVBUF, 12345).getOption(StandardSocketOptions.SO_RCVBUF) + "|"
                        + dc.getOption(StandardSocketOptions.SO_RCVBUF) + "|"
                        + ssc.getOption(StandardSocketOptions.SO_REUSEADDR);
                sc.close();
                ssc.close();
                dc.close();
                System.out.println("options=" + out + "|" + r(() -> sc.setOption(StandardSocketOptions.SO_RCVBUF, 1)) + "|"
                        + r(() -> ssc.getOption(StandardSocketOptions.SO_RCVBUF)));
            }
            case "socketChannel.unconnected" -> {
                SocketChannel c = SocketChannel.open();
                System.out.println("unconnected=" + r(() -> c.read(ByteBuffer.allocate(1))) + "|" + r(() -> c.write(ByteBuffer.allocate(1))) + "|" + r(() -> c.isConnected()) + "|" + r(() -> c.getLocalAddress()) + "|" + r(() -> c.shutdownInput()) + "|" + r(() -> c.socket().getInputStream()) + "|" + r(() -> c.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), 1))) + "|" + r(() -> c.bind(new InetSocketAddress(0))) + "|" + r(() -> c.setOption(StandardSocketOptions.SO_RCVBUF, 8192)) + "|" + r(() -> c.getOption(StandardSocketOptions.SO_RCVBUF)));
            }
            case "socketChannel.timeout" -> {
                try (ServerSocketChannel ss = listener(); SocketChannel c = SocketChannel.open(new InetSocketAddress(InetAddress.getLoopbackAddress(), ss.socket().getLocalPort()))) {
                    SocketChannel accepted = ss.accept();
                    accepted.socket().setSoTimeout(30);
                    long t = System.nanoTime();
                    String verdict = r(() -> accepted.socket().getInputStream().read());
                    long ms = (System.nanoTime() - t) / 1_000_000;
                    System.out.println("timeout=" + verdict + "@" + (ms >= 25 && ms < 1000));
                }
            }
            case "selector.contract" -> {
                try (ServerSocketChannel ss = listener(); SocketChannel c = SocketChannel.open(new InetSocketAddress(InetAddress.getLoopbackAddress(), ss.socket().getLocalPort())); Selector sel = Selector.open()) {
                    SocketChannel accepted = ss.accept();
                    accepted.configureBlocking(false);
                    accepted.register(sel, SelectionKey.OP_READ);
                    long t = System.nanoTime();
                    int none = sel.select(10);
                    long ms = (System.nanoTime() - t) / 1_000_000;
                    c.write(ByteBuffer.wrap(new byte[] {7}));
                    int ready = sel.select(1000);
                    Set<SelectionKey> keys = sel.selectedKeys();
                    int ops = keys.iterator().next().readyOps();
                    c.close();
                    int afterClose = sel.selectNow();
                    System.out.println("selector=" + none + "@" + (ms >= 5 && ms < 1000) + "|" + ready + "|" + ops + "|" + afterClose + "|" + r(() -> { sel.wakeup(); return sel.getClass().getSimpleName(); }) + "|" + r(() -> { sel.close(); return "closed"; }) + "|" + r(sel::isOpen) + "|" + r(() -> sel.selectNow()));
                }
            }
            case "selector.closed" -> {
                Selector sel = Selector.open();
                sel.close();
                System.out.println("closed=" + r(sel::isOpen) + "|" + r(() -> sel.selectNow()) + "|" + r(sel::keys) + "|" + r(() -> { sel.close(); return "again"; }));
            }
            case "serverSocketChannel.contract" -> {
                ServerSocketChannel ss = ServerSocketChannel.open();
                ss.configureBlocking(false);
                System.out.println("unbound=" + r(() -> ss.accept()) + "|" + r(ss::socket) + "|" + r(() -> ss.socket().getLocalPort()) + "|" + r(() -> ss.bind(null)) + "|" + (ss.socket().getLocalPort() > 0) + "|" + r(() -> ss.bind(null)) + "|" + r(() -> ss.accept()) + "|" + r(() -> ss.setOption(StandardSocketOptions.SO_RCVBUF, 4096)) + "|" + r(() -> ss.getOption(StandardSocketOptions.SO_RCVBUF)) + "|" + r(() -> ss.close()) + "|" + r(() -> ss.accept()) + "|" + r(ss::isOpen));
            }
            case "datagramChannel.contract" -> {
                try (DatagramChannel d = DatagramChannel.open().bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0)); DatagramChannel e = DatagramChannel.open()) {
                    d.configureBlocking(true);
                    e.send(ByteBuffer.wrap(new byte[] {1, 2}), new InetSocketAddress(InetAddress.getLoopbackAddress(), d.socket().getLocalPort()));
                    ByteBuffer buf = ByteBuffer.allocate(8);
                    SocketAddress n = d.receive(buf);
                    d.configureBlocking(false);
                    SocketAddress none = d.receive(buf);
                    d.configureBlocking(true);
                    e.send(ByteBuffer.wrap(new byte[] {3}), new InetSocketAddress(InetAddress.getLoopbackAddress(), d.socket().getLocalPort()));
                    buf.clear();
                    SocketAddress again = d.receive(buf);
                    System.out.println("dc=" + (n != null) + "|" + none + "|" + (again != null) + "|" + (d.socket().getLocalPort() > 0) + "|" + r(() -> { d.close(); return d.isOpen(); }) + "|" + r(() -> d.receive(buf)));
                }
            }
            case "async.contract" -> {
                try (AsynchronousServerSocketChannel ss = AsynchronousServerSocketChannel.open().bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0)); AsynchronousSocketChannel c = AsynchronousSocketChannel.open()) {
                    c.connect(ss.getLocalAddress()).get(2, TimeUnit.SECONDS);
                    AsynchronousSocketChannel accepted = ss.accept().get(2, TimeUnit.SECONDS);
                    accepted.write(ByteBuffer.wrap(new byte[] {5})).get(2, TimeUnit.SECONDS);
                    ByteBuffer buf = ByteBuffer.allocate(1);
                    int n = c.read(buf).get(2, TimeUnit.SECONDS);
                    accepted.close();
                    String eof = r(() -> c.read(buf).get(2, TimeUnit.SECONDS));
                    System.out.println("async=" + n + "|" + eof + "|" + r(() -> c.write(ByteBuffer.allocate(1)).get(2, TimeUnit.SECONDS)) + "|" + r(() -> { c.close(); return "closed"; }) + "|" + r(() -> c.read(buf).get(10, TimeUnit.MILLISECONDS)) + "|" + r(() -> ss.accept().get(10, TimeUnit.MILLISECONDS)) + "|" + r(() -> AsynchronousSocketChannel.open().read(buf)) + "|" + r(() -> AsynchronousSocketChannel.open().getLocalAddress()));
                }
            }
            default -> System.out.println("unknown probe " + a[0]);
        }
    }
}
