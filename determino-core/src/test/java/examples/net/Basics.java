package examples.net;

import java.io.IOException;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;

/** The simulated network's TCP semantics, one at a time. */
public final class Basics {
    private Basics() {}

    public static String refused() throws IOException {
        try (Socket s = new Socket("localhost", 4242)) {
            return "connected";
        } catch (ConnectException e) {
            return "refused";
        }
    }

    /** A socket from javax.net.SocketFactory's default factory, as JDBC drivers make them. */
    public static String socketFactory() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            Thread t = new Thread(() -> {
                try (Socket s = server.accept()) {
                    s.getOutputStream().write(42);
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            }, "server");
            t.start();
            try (Socket s = javax.net.SocketFactory.getDefault().createSocket()) {
                s.connect(new java.net.InetSocketAddress("localhost", server.getLocalPort()), 1000);
                int n = s.getInputStream().read();
                t.join();
                return "read " + n;
            }
        }
    }

    /** The server closes without writing: the client reads end of stream. */
    public static String endOfStream() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            Thread t = new Thread(() -> {
                try {
                    server.accept().close();
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            }, "server");
            t.start();
            try (Socket s = new Socket("localhost", server.getLocalPort())) {
                int n = s.getInputStream().read();
                t.join();
                return n == -1 ? "end of stream" : "read " + n;
            }
        }
    }

    /**
     * The peer closed normally (FIN), then we write: the write succeeds, the peer answers with a
     * reset, but the read still ends with the FIN (Linux, CLOSE_WAIT), and only the next write fails.
     */
    public static String writeAfterPeerClosed() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            Thread t = new Thread(() -> {
                try (Socket s = server.accept()) {
                    // closed at once, nothing unread
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }, "server");
            t.start();
            try (Socket s = new Socket("localhost", server.getLocalPort())) {
                t.join();
                Thread.sleep(100);
                s.getOutputStream().write("request".getBytes(StandardCharsets.UTF_8));
                Thread.sleep(100);
                String r = "read " + s.getInputStream().read();
                try {
                    s.getOutputStream().write("again".getBytes(StandardCharsets.UTF_8));
                    return r + ", then wrote";
                } catch (SocketException e) {
                    return r + ", then " + e.getMessage();
                }
            }
        }
    }

    /** As {@link #unreadDataResets}, but the client writes after the reset: on Linux the first write fails too. */
    public static String writeAfterReset() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            Object sent = new Object();
            boolean[] ready = new boolean[1];
            Thread t = new Thread(() -> {
                try (Socket s = server.accept()) {
                    synchronized (sent) {
                        while (!ready[0]) {
                            sent.wait();
                        }
                    }
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }, "server");
            t.start();
            try (Socket s = new Socket("localhost", server.getLocalPort())) {
                s.getOutputStream().write("request".getBytes(StandardCharsets.UTF_8));
                synchronized (sent) {
                    ready[0] = true;
                    sent.notifyAll();
                }
                t.join();
                Thread.sleep(10); // the reset has arrived
                try {
                    s.getOutputStream().write("more".getBytes(StandardCharsets.UTF_8));
                    return "write ok";
                } catch (SocketException e) {
                    return e.getMessage();
                }
            }
        }
    }

    /** The server closes with the client's request unread: TCP resets the connection, once a {@code Socket} has sent the end. */
    public static String unreadDataResets() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            Object sent = new Object();
            boolean[] ready = new boolean[1];
            Thread t = new Thread(() -> {
                try (Socket s = server.accept()) {
                    synchronized (sent) {
                        while (!ready[0]) {
                            sent.wait();
                        }
                    }
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }, "server");
            t.start();
            try (Socket s = new Socket("localhost", server.getLocalPort())) {
                s.getOutputStream().write("request".getBytes(StandardCharsets.UTF_8));
                synchronized (sent) {
                    ready[0] = true;
                    sent.notifyAll();
                }
                t.join();
                try {
                    return "read " + s.getInputStream().read();
                } catch (SocketException e) {
                    return e.getMessage();
                }
            }
        }
    }

    /** Nobody replies: a read with a timeout gives up after it, in virtual time. */
    public static String readTimeout() throws Exception {
        try (ServerSocket server = new ServerSocket(0); Socket s = new Socket("localhost", server.getLocalPort());
             Socket accepted = server.accept()) {
            s.setSoTimeout(25);
            long start = System.nanoTime();
            try {
                s.getInputStream().read();
                return "read";
            } catch (SocketTimeoutException e) {
                return "timed out after " + (System.nanoTime() - start) / 1_000_000 + " ms";
            }
        }
    }

    /** The client shuts down its output; the server reads to the end, then replies on the open half. */
    public static String halfClose() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            Thread t = new Thread(() -> {
                try (Socket s = server.accept()) {
                    byte[] all = s.getInputStream().readAllBytes();
                    s.getOutputStream().write(("got " + all.length).getBytes(StandardCharsets.UTF_8));
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            }, "server");
            t.start();
            try (Socket s = new Socket("localhost", server.getLocalPort())) {
                s.getOutputStream().write("twelve bytes".getBytes(StandardCharsets.UTF_8));
                s.shutdownOutput();
                String reply = new String(s.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                t.join();
                return reply;
            }
        }
    }

    /** UDP isn't simulated, but the type exists (code that mentions it loads) and opening one says so. */
    public static String datagram() throws Exception {
        try (java.nio.channels.DatagramChannel c = java.nio.channels.DatagramChannel.open()) {
            return "opened";
        } catch (UnsupportedOperationException e) {
            return "unsupported";
        }
    }

    /** {@code jdk.net.Sockets.supportedOptions} for a socket class: the sandbox's are its own. */
    public static String socketOptions() {
        return "SO_KEEPALIVE " + jdk.net.Sockets.supportedOptions(Socket.class).contains(java.net.StandardSocketOptions.SO_KEEPALIVE);
    }

    /** A select with nothing to do returns when another thread wakes it. */
    public static String selectorWakeup() throws Exception {
        try (Selector selector = Selector.open()) {
            Thread waker = new Thread(selector::wakeup, "waker");
            waker.start();
            int n = selector.select();
            waker.join();
            return "woken, " + n + " selected";
        }
    }

    /** Non-blocking writes into a connection nobody reads: accepted until it's full, then 0. */
    public static String backpressure() throws Exception {
        try (ServerSocketChannel server = ServerSocketChannel.open().bind(new InetSocketAddress(0))) {
            SocketChannel client = SocketChannel.open(server.getLocalAddress());
            SocketChannel accepted = server.accept();
            client.configureBlocking(false);
            long total = 0;
            int zeros = 0;
            while (zeros < 3) {
                int n = client.write(ByteBuffer.allocate(10));
                total += n;
                zeros = n == 0 ? zeros + 1 : 0;
            }
            // Reading makes room again.
            ByteBuffer drain = ByteBuffer.allocate(64);
            int read = accepted.read(drain);
            int more = client.write(ByteBuffer.allocate(10));
            client.close();
            accepted.close();
            return "full at " + total + ", room again: " + (read > 0 && more > 0);
        }
    }

    /** Two hosts listen on the same port; a client on a third reaches each by its address. */
    public static String hosts() throws Exception {
        StringBuilder sb = new StringBuilder();
        for (String host : new String[] {"10.0.0.1", "10.0.0.2"}) {
            nz.rd.determino.Guest.setHost(host);
            ServerSocket server = new ServerSocket(80);
            Thread t = new Thread(() -> {
                try (Socket s = server.accept()) {
                    s.getOutputStream().write((nz.rd.determino.Guest.host() + " saw " + s.getInetAddress().getHostAddress())
                            .getBytes(StandardCharsets.UTF_8));
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            }, "server-" + host);
            t.setDaemon(true);
            t.start();
        }
        nz.rd.determino.Guest.setHost("10.0.0.3");
        for (String host : new String[] {"10.0.0.1", "10.0.0.2"}) {
            try (Socket s = new Socket(host, 80)) {
                sb.append(new String(s.getInputStream().readAllBytes(), StandardCharsets.UTF_8)).append("; ");
            }
        }
        return sb.toString().trim();
    }

    /**
     * Named hosts have addresses of their own (cluster members compare them to tell each other
     * apart), stable from run to run: a server on "alpha" sees a client on "beta" at beta's address,
     * a connection to alpha's address reaches alpha, and each host's {@code getLocalHost()} is
     * itself. A channel's socket knows its channel.
     */
    public static String namedHosts() throws Exception {
        java.net.InetAddress alpha = java.net.InetAddress.getByName("alpha");
        java.net.InetAddress beta = java.net.InetAddress.getByName("beta");
        nz.rd.determino.Guest.setHost("alpha");
        String alphaLocal = java.net.InetAddress.getLocalHost().getHostAddress();
        java.nio.channels.ServerSocketChannel server = java.nio.channels.ServerSocketChannel.open();
        server.bind(new java.net.InetSocketAddress(5701));
        String[] seen = new String[1];
        Thread t = new Thread(() -> {
            try (java.nio.channels.SocketChannel s = server.accept()) {
                seen[0] = s.socket().getInetAddress().getHostAddress() + (s.socket().getChannel() == s ? " (own channel)" : "");
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }, "alpha-server");
        t.start();
        nz.rd.determino.Guest.setHost("beta");
        String betaLocal = java.net.InetAddress.getLocalHost().getHostAddress();
        try (java.nio.channels.SocketChannel c = java.nio.channels.SocketChannel.open(
                new java.net.InetSocketAddress(alpha.getHostAddress(), 5701))) {
            t.join();
        }
        return (alpha.equals(beta) ? "same" : "distinct")
                + (alpha.getHostAddress().equals(alphaLocal) && beta.getHostAddress().equals(betaLocal) ? ", local ok" : ", local wrong")
                + ", alpha saw " + (seen[0].startsWith(beta.getHostAddress()) ? "beta" : seen[0]) + seen[0].substring(beta.getHostAddress().length())
                + ", " + server.socket().getChannel().equals(server);
    }

    /**
     * A cut the test makes: the server on 10.0.0.1 replies at once, but the link to 10.0.0.3 is
     * cut for 500 ms, so a read with a 200 ms timeout times out, and the reply arrives once the
     * link heals (late, not lost).
     */
    public static String cut() throws Exception {
        nz.rd.determino.Guest.setHost("10.0.0.1");
        ServerSocket server = new ServerSocket(80);
        Thread t = new Thread(() -> {
            try (Socket s = server.accept()) {
                s.getInputStream().read();
                s.getOutputStream().write("pong".getBytes(StandardCharsets.UTF_8));
                s.getInputStream().read(); // Until the client closes.
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }, "server");
        t.setDaemon(true);
        t.start();
        nz.rd.determino.Guest.setHost("10.0.0.3");
        try (Socket s = new Socket("10.0.0.1", 80)) {
            long start = System.currentTimeMillis();
            nz.rd.determino.Guest.cut("10.0.0.3", "10.0.0.1", java.time.Duration.ofMillis(500));
            s.getOutputStream().write('p');
            s.setSoTimeout(200);
            String first;
            try {
                first = "read " + s.getInputStream().read();
            } catch (java.net.SocketTimeoutException e) {
                first = "timed out";
            }
            s.setSoTimeout(0);
            byte[] reply = s.getInputStream().readNBytes(4);
            return first + ", then " + new String(reply, StandardCharsets.UTF_8) + " at " + (System.currentTimeMillis() - start) / 100 * 100 + " ms";
        }
    }

    /** {@code new InetSocketAddress(name, port)} resolves a simulated host, and a socket to it reaches that host. */
    public static String socketAddressByName() throws Exception {
        nz.rd.determino.Guest.setHost("db");
        ServerSocket server = new ServerSocket(5432);
        Thread t = new Thread(() -> {
            try (Socket s = server.accept()) {
                s.getOutputStream().write('!');
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }, "server");
        t.setDaemon(true);
        t.start();
        nz.rd.determino.Guest.setHost("app");
        java.net.InetSocketAddress a = new java.net.InetSocketAddress("db", 5432);
        try (Socket s = new Socket()) {
            s.connect(new java.net.InetSocketAddress(a.getAddress(), a.getPort())); // as ZooKeeper's observers do
            return "resolved " + !a.isUnresolved() + ", " + a.getHostString() + ", read " + (char) s.getInputStream().read();
        }
    }

    /**
     * A connect attempted while the link is cut, given up on (connect timeout) and closed: once the link heals, the
     * server must not be left with a connection that never ends (on real TCP the SYN was dropped, so there's none).
     */
    public static String connectTimedOutDuringCut() throws Exception {
        nz.rd.determino.Guest.setHost("srv");
        ServerSocket server = new ServerSocket(7000);
        StringBuilder seen = new StringBuilder();
        Thread t = new Thread(() -> {
            try {
                server.setSoTimeout(1000);
                try (Socket s = server.accept()) {
                    s.setSoTimeout(1000);
                    int b = s.getInputStream().read();
                    synchronized (seen) { seen.append("accepted, read ").append(b); }
                }
            } catch (java.net.SocketTimeoutException e) {
                synchronized (seen) { seen.append("nothing accepted"); }
            } catch (IOException e) {
                synchronized (seen) { seen.append("accepted, then ").append(e.getMessage()); }
            }
        }, "server");
        t.setDaemon(true);
        t.start();
        nz.rd.determino.Guest.setHost("cli");
        nz.rd.determino.Guest.cut("cli", "srv", java.time.Duration.ofMillis(500));
        String first;
        try (Socket s = new Socket()) {
            s.connect(new java.net.InetSocketAddress("srv", 7000), 100);
            first = "connected";
        } catch (java.net.SocketTimeoutException e) {
            first = "timed out";
        }
        t.join();
        synchronized (seen) { return first + "; " + seen; }
    }

    /**
     * A channel bound through its {@code socket()} (as ZooKeeper's NIOServerCnxnFactory does): the channel is bound,
     * its selector sees the connection, and it accepts it.
     */
    public static String bindThroughSocket() throws Exception {
        ServerSocketChannel server = ServerSocketChannel.open();
        server.socket().setReuseAddress(true);
        server.socket().bind(new InetSocketAddress(4243));
        server.configureBlocking(false);
        Selector selector = Selector.open();
        server.register(selector, java.nio.channels.SelectionKey.OP_ACCEPT);
        try (Socket client = new Socket("localhost", 4243)) {
            int n = selector.select(1000);
            SocketChannel accepted = server.accept();
            String r = "bound " + server.socket().isBound() + " port " + server.socket().getLocalPort() + ", " + n + " selected, accepted "
                    + (accepted != null);
            server.socket().close();
            return r + ", channel open " + server.isOpen();
        }
    }

    /**
     * A channel's {@code socket()} taken before it connects (as ZooKeeper's client does): a view of the channel, which
     * sees it connect and close.
     */
    public static String socketBeforeConnect() throws Exception {
        ServerSocketChannel server = ServerSocketChannel.open();
        server.bind(new InetSocketAddress(4244));
        SocketChannel channel = SocketChannel.open();
        Socket view = channel.socket();
        String before = "before " + view.isConnected() + " " + view.getRemoteSocketAddress();
        channel.connect(new InetSocketAddress("localhost", 4244));
        SocketChannel accepted = server.accept();
        String after = "after " + view.isConnected() + " port " + view.getPort() + " local " + (view.getLocalPort() > 0)
                + " same " + (channel.socket() == view);
        view.shutdownInput();
        String shut = "input shut " + view.isInputShutdown();
        view.close();
        String closed = "closed " + view.isClosed() + " channel open " + channel.isOpen();
        accepted.close();
        server.close();
        return String.join(", ", before, after, shut, closed);
    }
}
