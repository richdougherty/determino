package nz.rd.determino.net;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * A TCP proxy on a real JVM, between a client and one server, that injects network faults: partitions (in either
 * direction or both), delays, dropped frames, and connections closed or reset. A reproducer points the client at
 * {@link #port()} instead of the server, and the program under test is left unmodified.
 *
 * <p>Bytes are forwarded as they arrive. When a protocol is length-prefixed ({@link Framing}), the proxy also finds
 * the frame boundaries as it copies, like a packet capture, so that a hook can act on one message ({@link
 * #onFrame}): let it through, drop it, or drop it and reset the connection; and so that something can be done the
 * moment a message has been delivered ({@link #afterFrame}), before any byte after it is forwarded.
 *
 * <p>A partition stops forwarding in its direction. Bytes that arrive during one wait in the proxy until {@link
 * #heal}, as TCP would retransmit them, and so does the end of a side's stream; connections are accepted but carry
 * nothing. The switch is checked after
 * every read from the socket, and again between frames, not only before a read: a thread already blocked in {@code
 * read()} when the partition starts must not forward what it then reads. (A proxy that checked only before the read
 * once let a request through a partition and hid the bug it was built to show.)
 *
 * <p>Every method may be called from any thread. Each accepted connection gets an id, from 1, and {@link #log()}
 * records connections and faults in order.
 */
public final class FaultProxy implements AutoCloseable {

    /** Which way bytes flow: {@link #UP} from the client to the server, {@link #DOWN} from the server back. */
    public enum Direction {
        UP,
        DOWN
    }

    /** What to do with a frame: forward it, drop it, or drop it and reset the connection (both sides). */
    public enum Verdict {
        FORWARD,
        DROP,
        DROP_AND_RESET
    }

    /**
     * How to find frame boundaries in a byte stream: frames start with a big-endian length of {@code lengthBytes}
     * bytes (1 to 4) that counts the bytes after it, and a hook sees the first {@code headerBytes} bytes of each
     * frame, the length included.
     *
     * @param lengthBytes the size of the length prefix
     * @param headerBytes how much of each frame {@link Frame#header()} holds (at least {@code lengthBytes}); a frame
     *                    shorter than this is shown whole
     */
    public record Framing(int lengthBytes, int headerBytes) {
        public Framing {
            if (lengthBytes < 1 || lengthBytes > 4 || headerBytes < lengthBytes)
                throw new IllegalArgumentException("lengthBytes " + lengthBytes + ", headerBytes " + headerBytes);
        }

        /** A 4-byte length prefix (Kafka, ZooKeeper, many RPC protocols), and the first {@code headerBytes} shown. */
        public static Framing int32(int headerBytes) {
            return new Framing(4, headerBytes);
        }
    }

    /**
     * A frame passing through: its connection, direction, index on that connection in that direction (from 0), and
     * its first bytes ({@link Framing#headerBytes()}, the length prefix included).
     */
    public record Frame(Connection connection, Direction direction, long index, byte[] header) {
        /** The big-endian signed int of 4 bytes at {@code offset} in the header. */
        public int int32(int offset) {
            return ((header[offset] & 0xff) << 24)
                    | ((header[offset + 1] & 0xff) << 16)
                    | ((header[offset + 2] & 0xff) << 8)
                    | (header[offset + 3] & 0xff);
        }

        /** The big-endian signed short of 2 bytes at {@code offset} in the header. */
        public short int16(int offset) {
            return (short) (((header[offset] & 0xff) << 8) | (header[offset + 1] & 0xff));
        }
    }

    /** Decides what happens to a frame. Runs on the proxy thread for its direction, so it may block it. */
    @FunctionalInterface
    public interface FrameHook {
        Verdict apply(Frame frame) throws InterruptedException;
    }

    /** One proxied connection: its id, and a place for a hook to keep per-connection protocol state. */
    public static final class Connection {
        private final int id;
        private final Socket client;
        private final Socket server;
        private final Map<String, Object> attributes = new ConcurrentHashMap<>();
        private final AtomicInteger open = new AtomicInteger(2); // Directions that haven't ended.

        Connection(int id, Socket client, Socket server) {
            this.id = id;
            this.client = client;
            this.server = server;
        }

        public int id() {
            return id;
        }

        /** Per-connection state for hooks, for example the request a response answers. */
        public Map<String, Object> attributes() {
            return attributes;
        }

        @Override
        public String toString() {
            return "connection " + id;
        }
    }

    private final ServerSocket server;
    private final InetSocketAddress target;
    private final Framing framing;
    private final Set<Connection> connections = ConcurrentHashMap.newKeySet();
    private final List<String> log = new CopyOnWriteArrayList<>();
    private final AtomicInteger nextId = new AtomicInteger(1);
    private final AtomicLong[] bytes = {new AtomicLong(), new AtomicLong()};
    private final AtomicLong[] dropped = {new AtomicLong(), new AtomicLong()};

    private final Object lock = new Object();
    private final Set<Direction> partitioned = EnumSet.noneOf(Direction.class);
    private final long[] delayNanos = new long[2];

    private volatile FrameHook onFrame = f -> Verdict.FORWARD;
    private volatile Consumer<Frame> afterFrame = f -> {};
    private volatile boolean closed;

    /**
     * Listens on an ephemeral port of the loopback address and forwards to {@code targetHost:targetPort}, with no
     * framing: frame hooks never run.
     */
    public static FaultProxy start(String targetHost, int targetPort) throws IOException {
        return new FaultProxy(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                new InetSocketAddress(targetHost, targetPort),
                null);
    }

    /** As {@link #start(String, int)}, with frames found by {@code framing}, so the frame hooks run. */
    public static FaultProxy start(String targetHost, int targetPort, Framing framing) throws IOException {
        return new FaultProxy(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                new InetSocketAddress(targetHost, targetPort),
                framing);
    }

    /**
     * Listens on {@code listen} (port 0 for an ephemeral one) and forwards to {@code target}.
     *
     * @param framing how to find frames, or null to forward bytes without looking at them
     */
    public FaultProxy(InetSocketAddress listen, InetSocketAddress target, Framing framing) throws IOException {
        this.target = target;
        this.framing = framing;
        this.server = new ServerSocket();
        try {
            server.setReuseAddress(true);
            server.bind(listen);
        } catch (IOException | RuntimeException e) {
            server.close(); // Nobody else can: the caller gets no proxy.
            throw e;
        }
        daemon("fault-proxy-accept-" + server.getLocalPort(), this::acceptLoop);
    }

    /** The port clients connect to. */
    public int port() {
        return server.getLocalPort();
    }

    /** Stops forwarding in the given directions (both when none are given) until {@link #heal}. */
    public void partition(Direction... directions) {
        synchronized (lock) {
            partitioned.addAll(directions.length == 0 ? EnumSet.allOf(Direction.class) : List.of(directions));
        }
        log("partition " + (directions.length == 0 ? "both" : List.of(directions)));
    }

    /** Resumes forwarding in every direction; what arrived meanwhile is forwarded first, in order. */
    public void heal() {
        synchronized (lock) {
            partitioned.clear();
            lock.notifyAll();
        }
        log("heal");
    }

    /** Whether forwarding in {@code direction} is stopped. */
    public boolean partitioned(Direction direction) {
        synchronized (lock) {
            return partitioned.contains(direction);
        }
    }

    /** Holds every chunk read in {@code direction} for this long before forwarding it (0 for none). */
    public void delay(Direction direction, java.time.Duration delay) {
        synchronized (lock) {
            delayNanos[direction.ordinal()] = delay.toNanos();
        }
        log("delay " + direction + " " + delay.toMillis() + " ms");
    }

    /**
     * Sets what happens to each frame (by default, every frame is forwarded). The hook runs when a frame's header has
     * arrived and before any of it is forwarded.
     *
     * @throws IllegalStateException if the proxy has no {@link Framing}: it finds no frames, so the hook would never run
     */
    public void onFrame(FrameHook hook) {
        framed(hook);
        this.onFrame = hook == null ? f -> Verdict.FORWARD : hook;
    }

    /**
     * Runs {@code action} after each forwarded frame has been written and flushed to the other side, before any
     * later byte in that direction is forwarded.
     *
     * @throws IllegalStateException if the proxy has no {@link Framing}: it finds no frames, so the action would never run
     */
    public void afterFrame(Consumer<Frame> action) {
        framed(action);
        this.afterFrame = action == null ? f -> {} : action;
    }

    private void framed(Object hook) {
        if (hook != null && framing == null) {
            throw new IllegalStateException("this proxy finds no frames: start it with a Framing");
        }
    }

    /** Closes every open connection, both sides, with a normal TCP close (FIN). New connections are still accepted. */
    public void closeAll() {
        for (Connection c : new ArrayList<>(connections)) close(c, false);
        log("close all");
    }

    /** Resets every open connection, both sides (TCP RST). New connections are still accepted. */
    public void resetAll() {
        for (Connection c : new ArrayList<>(connections)) close(c, true);
        log("reset all");
    }

    /** The connections open now. */
    public Set<Connection> connections() {
        return Set.copyOf(connections);
    }

    /** How many connections were accepted so far. */
    public int accepted() {
        return nextId.get() - 1;
    }

    /** Bytes forwarded in {@code direction} so far. */
    public long bytes(Direction direction) {
        return bytes[direction.ordinal()].get();
    }

    /** Frames dropped in {@code direction} so far. */
    public long dropped(Direction direction) {
        return dropped[direction.ordinal()].get();
    }

    /** Connections and faults, in order: "connection 1 open", "partition [UP]", "connection 2 DOWN frame 3 dropped". */
    public List<String> log() {
        return List.copyOf(log);
    }

    /** Stops listening and closes every connection. What a partition or a delay was holding is never forwarded. */
    @Override
    public void close() throws IOException {
        synchronized (lock) {
            closed = true;
            lock.notifyAll();
        }
        server.close();
        for (Connection c : new ArrayList<>(connections)) close(c, false);
    }

    private void acceptLoop() {
        while (!closed) {
            Socket client;
            try {
                client = server.accept();
            } catch (IOException e) {
                return;
            }
            Socket upstream = new Socket();
            try {
                upstream.connect(target);
                client.setTcpNoDelay(true);
                upstream.setTcpNoDelay(true);
            } catch (IOException e) {
                log("connect to " + target + " failed: " + e.getMessage());
                quietClose(client);
                quietClose(upstream);
                continue;
            }
            Connection c = new Connection(nextId.getAndIncrement(), client, upstream);
            connections.add(c);
            log(c + " open");
            if (closed) { // After close() had closed those there were: this one is nobody's.
                close(c, false);
                return;
            }
            daemon("fault-proxy-" + c.id + "-up", () -> pump(c, Direction.UP, client, upstream));
            daemon("fault-proxy-" + c.id + "-down", () -> pump(c, Direction.DOWN, upstream, client));
        }
    }

    /**
     * Copies one direction of one connection until its sender ends it, which is passed on as that (a half-close), and
     * the connection closes when both have ended; or until it breaks, or the proxy closes it.
     */
    private void pump(Connection c, Direction d, Socket from, Socket to) {
        byte[] buf = new byte[16384];
        Framer framer = framing == null ? null : new Framer(c, d);
        boolean ended = false;
        try {
            InputStream in = from.getInputStream();
            OutputStream out = to.getOutputStream();
            for (; ; ) {
                int n = in.read(buf);
                delay(d);
                awaitForwarding(d); // after the read: what arrives during a partition waits for the heal
                if (n < 0) {
                    to.shutdownOutput();
                    ended = true;
                    break;
                }
                if (framer == null) {
                    write(out, d, buf, 0, n);
                    out.flush();
                } else if (!framer.feed(buf, n, out)) {
                    break;
                }
            }
        } catch (IOException | InterruptedException e) {
            // closed or reset
        } finally {
            if (c.open.decrementAndGet() == 0 || !ended) {
                if (connections.remove(c)) log(c + " closed");
                quietClose(from);
                quietClose(to);
            }
        }
    }

    /** Finds frames in one direction's bytes and applies the hooks. */
    private final class Framer {
        private final Connection c;
        private final Direction d;
        private final byte[] head = new byte[framing.headerBytes()];
        private int headFill;
        private long frameLeft; // bytes of the current frame not yet passed, after its header
        private boolean dropping;
        private Frame current;
        private long index;

        Framer(Connection c, Direction d) {
            this.c = c;
            this.d = d;
        }

        /** Passes {@code n} bytes of {@code buf} on; false once the connection was reset by a hook. */
        boolean feed(byte[] buf, int n, OutputStream out) throws IOException, InterruptedException {
            int off = 0;
            while (off < n) {
                if (current == null) {
                    // Collect the header; decide when it is whole (or the frame is shorter than a header).
                    int take = Math.min(n - off, wantedHead() - headFill);
                    System.arraycopy(buf, off, head, headFill, take);
                    headFill += take;
                    off += take;
                    if (headFill < wantedHead()) continue;
                    long length = length();
                    current = new Frame(c, d, index++, java.util.Arrays.copyOf(head, headFill));
                    frameLeft = framing.lengthBytes() + length - headFill;
                    Verdict v = onFrame.apply(current);
                    awaitForwarding(d); // the hook may have started a partition
                    if (v == Verdict.DROP_AND_RESET) {
                        dropped[d.ordinal()].incrementAndGet();
                        log(c + " " + d + " frame " + current.index() + " dropped, connection reset");
                        close(c, true);
                        return false;
                    }
                    dropping = v == Verdict.DROP;
                    if (dropping) {
                        dropped[d.ordinal()].incrementAndGet();
                        log(c + " " + d + " frame " + current.index() + " dropped");
                    } else {
                        write(out, d, head, 0, headFill);
                    }
                } else {
                    int take = (int) Math.min(n - off, frameLeft);
                    if (!dropping) write(out, d, buf, off, take);
                    frameLeft -= take;
                    off += take;
                }
                if (current != null && frameLeft == 0) endFrame(out, off < n);
            }
            out.flush();
            return true;
        }

        /** The header bytes wanted: all of them, or the whole frame if the length says it is shorter. */
        private int wantedHead() {
            if (headFill < framing.lengthBytes()) return framing.lengthBytes();
            long whole = framing.lengthBytes() + length();
            return (int) Math.min(framing.headerBytes(), whole);
        }

        private long length() {
            long v = 0;
            for (int i = 0; i < framing.lengthBytes(); i++) v = (v << 8) | (head[i] & 0xff);
            if (framing.lengthBytes() == 4) v = (int) v; // signed, as the protocols that use 4 bytes read it
            return Math.max(0, v);
        }

        private void endFrame(OutputStream out, boolean more) throws IOException, InterruptedException {
            Frame f = current;
            boolean forwarded = !dropping;
            current = null;
            headFill = 0;
            dropping = false;
            if (forwarded) {
                out.flush();
                afterFrame.accept(f);
            }
            // The rest of this read belongs to the next frame: respect a partition started meanwhile.
            if (more) awaitForwarding(d);
        }
    }

    private void write(OutputStream out, Direction d, byte[] b, int off, int len) throws IOException {
        // Counted before the write, so a peer that has the bytes back also sees them counted.
        bytes[d.ordinal()].addAndGet(len);
        out.write(b, off, len);
    }

    /** Waits for a partition of {@code d} to heal. */
    private void awaitForwarding(Direction d) throws InterruptedException, IOException {
        synchronized (lock) {
            while (partitioned.contains(d) && !closed) lock.wait();
            if (closed) throw new IOException("the proxy is closed");
        }
    }

    /** Holds what was just read for {@code d}'s delay: once, however many frames are in it. */
    private void delay(Direction d) throws InterruptedException {
        long delay;
        synchronized (lock) {
            delay = delayNanos[d.ordinal()];
        }
        if (delay > 0) Thread.sleep(delay / 1_000_000, (int) (delay % 1_000_000));
    }

    private void close(Connection c, boolean reset) {
        if (reset) {
            for (Socket s : new Socket[] {c.client, c.server}) {
                try {
                    s.setSoLinger(true, 0);
                } catch (IOException ignored) {
                    // already closed
                }
            }
        }
        quietClose(c.client);
        quietClose(c.server);
        if (connections.remove(c)) log(c + (reset ? " reset" : " closed"));
    }

    private void log(String event) {
        log.add(event);
    }

    private static void quietClose(Socket s) {
        try {
            s.close();
        } catch (IOException ignored) {
            // already closed
        }
    }

    private static void daemon(String name, Runnable r) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        t.start();
    }
}
