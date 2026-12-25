package nz.rd.determino.interp.os;

import java.io.ByteArrayOutputStream;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;

/**
 * The run's own network: one host, loopback only, TCP only. Nothing here reaches the host's sockets. Rules are the
 * spec's sockets.md, by number.
 *
 * <p>A connection is two directions, each a queue of bytes in order with none lost or doubled, and no message
 * boundaries (T1). A read takes any non-empty prefix of what is queued, the caller's choice of how much (T2: "a read
 * returns as soon as it has any bytes"); with nothing queued it must wait, unless the direction has ended: then it is
 * the end of the stream (E1). A write says nothing of delivery (T3). Each queue holds so many bytes (65536 unless
 * -Dinterp.net.queue says otherwise): a write takes what fits, and with a full queue the writer waits for the reader,
 * without bound if the reader never reads (S4).
 *
 * <p>A connect to a port nobody listens on is refused (C1). A connect to a listener completes at once, before any
 * accept, and the client may write into it (C3).
 *
 * <p>Closing ends the closer's output in order (E6, default linger). A reset throws away what is queued in both
 * directions, and reads and writes at both ends then fail (E2); it happens when the caller says (a program asks for
 * that where it may happen, through the referee's Wire service).
 *
 * <p><b>A reset from the peer</b> (the facts pages linux-sockets.md "Closing" and "Writing after the peer has
 * closed", mac-windows.md section 2) is another thing: one end's system tells the other that nobody is there. It is
 * sent by a close that leaves bytes unread (E3), by a close with linger 0 (E6), and in answer to a write that
 * arrives at a closed socket (E5: so the first write after the peer's close succeeds, and what comes later is the
 * reset's doing). Bytes that had arrived before it are still read. What the calls after it say differs by system;
 * so does how many connections a listener holds for accept (C2). This class has the mechanism and asks the
 * questions at its end; {@link LinuxTcp}, {@link MacTcp} and {@link WindowsTcp} answer them, each answer with the
 * fact it is from.
 *
 * <p>Our reading: the one queue of a direction stands for the sender's buffer, the wire and the receiver's buffer
 * together, and nothing is in flight: so what a reset over a path with delay loses (linux-sockets.md, the 5 ms
 * rows), and the sizes at which loopback itself begins to lose (128,000 of 1,000,000), are not here. Not modelled:
 * delay and loss as steps (a segment in flight is only ever seen as a read that took less), a peer's death (S1, S2,
 * S5), keep-alive (S3), Nagle (T5), port reuse rules (C5 beyond "port 0 gives a free port"), any address but
 * loopback, UDP (D1 to D4), a close while another thread is in a write. A wait with a time limit is the caller's
 * business (the clock's), not this class's.
 */
public abstract class Loopback implements Network {
    /** An operation the system refuses; the message is what a program would be told. */
    private static final class Direction {
        final ByteArrayOutputStream queued = new ByteArrayOutputStream();
        int taken;
        boolean ended;
        /** The reader's side is closed: what is written from now on goes nowhere. */
        boolean readerGone;
        boolean reset;

        int waiting() {
            return queued.size() - taken;
        }
    }

    private static final class Socket {
        int port = -1;
        ArrayDeque<Socket> toAccept; // listening
        Direction in, out; // connected
        int peerPort = -1;
        boolean inShut;
        int connection;
        boolean waits = true;
        /** A listener: the number given to listen. */
        int backlog;
        /** The other end of the connection, there or closed. */
        Socket peer;
        /** SO_LINGER in seconds; -1 is off, the default. */
        int linger = -1;
        /** The options that were set and have no effect here. */
        final java.util.TreeMap<String, Integer> options = new java.util.TreeMap<>();
        /** The reset that came from the peer, if one did. */
        PeerReset got;
        /** Whether a call on this socket has been told of that reset. */
        boolean told;
        /** Whether a write on this socket has failed for it. */
        boolean writeFailed;
    }

    /**
     * A reset as the socket that receives it knows it. {@code endCameFirst}: the peer had ended its output before, so
     * the end of the stream arrived ahead of the reset. {@code aborted}: the peer closed with linger 0.
     */
    protected record PeerReset(boolean endCameFirst, boolean aborted) {}

    /** What a call after a reset finds: whether a call before it was told, and whether a write has failed. */
    protected record After(PeerReset reset, boolean toldBefore, boolean aWriteFailed) {}

    private final Map<Integer, Socket> sockets = new TreeMap<>();
    private final Map<Integer, Socket> listeners = new TreeMap<>();
    private int nextDescriptor = 1000;
    private int nextPort = 49152;
    private int connections;

    private Socket socket(int fd) throws Refused {
        Socket s = sockets.get(fd);
        if (s == null) {
            throw new Refused("Socket closed");
        }
        return s;
    }

    /**
     * What an operation on this descriptor touches, as a number: two operations with different numbers don't affect
     * each other, except through {@link #NUMBERS}. A connection's two ends share one; a listener's is its port.
     */
    @Override
    public int place(int fd) {
        Socket s = sockets.get(fd);
        return s == null ? 100_000 + fd : s.connection > 0 ? 200_000 + s.connection : s.toAccept != null ? s.port : 100_000 + fd;
    }

    @Override
    public int open() {
        sockets.put(nextDescriptor, new Socket());
        return nextDescriptor++;
    }

    /** Port 0 is some free port (C5). */
    @Override
    public void bind(int fd, int port) throws Refused {
        Socket s = socket(fd);
        if (port != 0 && listeners.containsKey(port)) {
            throw new Refused("Address already in use");
        }
        s.port = port != 0 ? port : nextPort++;
    }

    @Override
    public void listen(int fd, int backlog) throws Refused {
        Socket s = socket(fd);
        s.backlog = backlog;
        s.toAccept = new ArrayDeque<>();
        listeners.put(s.port, s);
    }

    /** The socket's port, or -1: for naming what an operation touches, so it refuses nothing. */
    @Override
    public int portOf(int fd) {
        Socket s = sockets.get(fd);
        return s == null ? -1 : s.port;
    }

    @Override
    public boolean isOpen(int fd) {
        return sockets.containsKey(fd);
    }

    @Override
    public boolean listens(int fd) {
        Socket s = sockets.get(fd);
        return s != null && s.toAccept != null;
    }

    @Override
    public int localPort(int fd) throws Refused {
        return socket(fd).port;
    }

    @Override
    public int peerPort(int fd) throws Refused {
        return socket(fd).peerPort;
    }

    @Override
    public void connect(int fd, int port) throws Refused {
        Socket s = socket(fd);
        Socket l = listeners.get(port);
        if (l == null) {
            throw new Refused(nobodyListens());
        }
        if (full(l)) {
            throw new Refused(aConnectToAFullListener());
        }
        if (s.port < 0) {
            s.port = nextPort++;
        }
        Socket far = new Socket();
        far.port = port;
        far.peerPort = s.port;
        far.options.putAll(l.options);
        s.peerPort = port;
        s.out = far.in = new Direction();
        s.in = far.out = new Direction();
        s.connection = far.connection = ++connections;
        s.peer = far;
        far.peer = s;
        l.toAccept.add(far);
    }

    private boolean full(Socket listener) {
        return listener.toAccept.size() >= connectionsAListenerHolds(listener.backlog);
    }

    /** False while the port's listener holds all the connections it may and the system makes further ones wait (C2). */
    @Override
    public boolean canConnect(int port) {
        Socket l = listeners.get(port);
        return l == null || !full(l) || aConnectToAFullListener() != null;
    }

    @Override
    public boolean canAccept(int fd) throws Refused {
        return !socket(fd).toAccept.isEmpty();
    }

    /** The descriptor of the next completed connection; {@link #canAccept} first. */
    @Override
    public int accept(int fd) throws Refused {
        sockets.put(nextDescriptor, socket(fd).toAccept.remove());
        return nextDescriptor++;
    }

    /** How many bytes a read could take now: 0 if it must wait, -1 at the end of the stream. */
    @Override
    public int readable(int fd) throws Refused {
        Socket s = socket(fd);
        if (s.in == null) {
            throw new Refused("Socket is not connected");
        }
        if (s.in.reset) {
            throw new Refused("Connection reset");
        }
        if (s.inShut) {
            return -1;
        }
        if (s.in.waiting() > 0) {
            return s.in.waiting(); // what arrived before a reset is still read
        }
        if (s.got != null) {
            Refused says = aReadAfterAReset(new After(s.got, s.told, s.writeFailed));
            s.told = true;
            if (says != null) {
                throw says;
            }
            return -1;
        }
        return s.in.ended ? -1 : 0;
    }

    /** Whether a reader would not wait: there are bytes, the end, or the socket is gone. */
    @Override
    public boolean readReady(int fd) {
        Socket s = sockets.get(fd);
        return s == null || s.in == null || s.inShut || s.in.reset || s.in.waiting() > 0 || s.in.ended || s.got != null;
    }

    @Override
    public boolean acceptReady(int fd) {
        Socket s = sockets.get(fd);
        return s == null || s.toAccept == null || !s.toAccept.isEmpty();
    }

    @Override
    public long taken() {
        long sum = 0;
        for (Map.Entry<Integer, Socket> e : sockets.entrySet()) {
            if (e.getValue().in != null) {
                sum += (31L * e.getKey() + 1) * e.getValue().in.taken;
            }
        }
        return sum;
    }

    /** Takes {@code n} bytes, at most {@link #readable}. */
    @Override
    public byte[] read(int fd, int n) throws Refused {
        Direction d = socket(fd).in;
        byte[] all = d.queued.toByteArray();
        byte[] b = Arrays.copyOfRange(all, d.taken, d.taken + n);
        d.taken += n;
        return b;
    }

    @Override
    public void write(int fd, byte[] b) throws Refused {
        Socket s = socket(fd);
        if (s.out == null) {
            throw new Refused("Socket is not connected");
        }
        if (s.out.reset) {
            throw new Refused("Connection reset");
        }
        if (s.out.ended) {
            throw new Refused("Broken pipe");
        }
        if (s.got != null) {
            Refused says = aWriteAfterAReset(new After(s.got, s.told, s.writeFailed));
            s.told = true;
            s.writeFailed = true;
            throw says;
        }
        if (s.out.readerGone) {
            // E5: the write goes out, nobody is there, and the peer's system answers with a reset.
            s.got = new PeerReset(s.in.ended, false);
            return;
        }
        s.out.queued.write(b, 0, b.length);
    }

    @Override
    public void shutdownOutput(int fd) throws Refused {
        Socket s = socket(fd);
        if (s.out != null) {
            s.out.ended = true;
        }
    }

    @Override
    public void shutdownInput(int fd) throws Refused {
        socket(fd).inShut = true;
    }

    @Override
    public void close(int fd) {
        Socket s = sockets.remove(fd);
        if (s == null) {
            return;
        }
        if (s.toAccept != null) {
            listeners.remove(s.port);
            for (Socket far : s.toAccept) {
                far.out.ended = true;
                far.in.readerGone = true;
            }
        }
        if (s.out != null) {
            boolean endedBefore = s.out.ended;
            boolean unread = s.in.waiting() > 0; // an end alone is nothing unread (linux-sockets.md, __tcp_close)
            s.out.ended = true;
            s.in.readerGone = true;
            if (unread || s.linger == 0) {
                Socket peer = s.peer;
                if (peer.got == null) {
                    peer.got = new PeerReset(endedBefore, s.linger == 0);
                }
                if (s.linger == 0 && anAbortDropsWhatHadArrived()) {
                    peer.in.taken = peer.in.queued.size();
                }
            }
        }
    }

    @Override
    public void setLinger(int fd, int seconds) throws Refused {
        socket(fd).linger = seconds;
    }

    @Override
    public void setOption(int fd, String option, int value) throws Refused {
        socket(fd).options.put(option, value);
    }

    @Override
    public Integer option(int fd, String option) throws Refused {
        return socket(fd).options.get(option);
    }

    @Override
    public int linger(int fd) throws Refused {
        return socket(fd).linger;
    }

    @Override
    public int writable(int fd) throws Refused {
        Socket s = socket(fd);
        if (s.out == null || s.out.reset || s.out.ended || s.out.readerGone || s.got != null) {
            return Integer.MAX_VALUE; // the write itself says what is wrong, or goes nowhere
        }
        return Math.max(0, queueSize - s.out.waiting());
    }

    @Override
    public boolean writeReady(int fd) {
        Socket s = sockets.get(fd);
        return s == null || s.out == null || s.out.reset || s.out.ended || s.out.readerGone || s.got != null || s.out.waiting() < queueSize;
    }

    @Override
    public boolean waits(int fd) {
        Socket s = sockets.get(fd);
        return s == null || s.waits;
    }

    @Override
    public void setWaits(int fd, boolean waits) {
        Socket s = sockets.get(fd);
        if (s != null) {
            s.waits = waits;
        }
    }

    /** Our reading (no page of the spec is about names): "localhost" is this host; no other name is known. */
    @Override
    public boolean knows(String hostName) {
        return hostName.equalsIgnoreCase("localhost");
    }

    private java.util.List<Direction> live() {
        java.util.Map<Integer, Direction> byConnection = new TreeMap<>();
        for (Socket s : sockets.values()) {
            if (s.connection > 0 && !s.in.reset) {
                byConnection.put(s.connection, s.in);
            }
        }
        for (Socket l : listeners.values()) {
            for (Socket s : l.toAccept) {
                if (!s.in.reset) {
                    byConnection.putIfAbsent(s.connection, s.in);
                }
            }
        }
        return new java.util.ArrayList<>(byConnection.values());
    }

    @Override
    public int connections() {
        return live().size();
    }

    /** Both directions' queued bytes are thrown away, and reads and writes at both ends fail from now on (E2). */
    @Override
    public void reset(int which) {
        Direction one = live().get(which);
        for (Socket s : sockets.values()) {
            if (s.in == one || s.out == one) {
                for (Direction d : new Direction[] {s.in, s.out}) {
                    d.reset = true;
                    d.taken = d.queued.size();
                }
            }
        }
        for (Socket l : listeners.values()) {
            for (Socket s : l.toAccept) {
                if (s.in == one || s.out == one) {
                    s.in.reset = s.out.reset = true;
                    s.in.taken = s.in.queued.size();
                    s.out.taken = s.out.queued.size();
                }
            }
        }
    }

    /** With a queue of this many bytes for each direction of each connection. */
    protected Loopback(int queueSize) {
        this.queueSize = queueSize;
    }

    // ---- what a system says ----

    /** How many connections nobody has accepted yet a listener holds, for the number its listen was given (C2). */
    protected abstract int connectionsAListenerHolds(int backlog);

    /** What a connect is told when the listener holds all it may; null if it is told nothing and waits. */
    protected abstract String aConnectToAFullListener();

    /** What a connect is told when nobody listens on the port (C1). */
    protected abstract String nobodyListens();

    /** What a read is told after a reset from the peer, once the bytes that came before it are read; null for the end of the stream. */
    protected abstract Refused aReadAfterAReset(After a);

    /** What a write is told after a reset from the peer. */
    protected abstract Refused aWriteAfterAReset(After a);

    /** Whether a close with linger 0 also takes from the peer the bytes that had arrived and were not read. */
    protected abstract boolean anAbortDropsWhatHadArrived();

    private final int queueSize;

    @Override
    public void state(nz.rd.determino.interp.Digest d) {
        // Sockets and directions are named by the order they are first met in, which the sorted tables fix.
        java.util.IdentityHashMap<Object, Integer> met = new java.util.IdentityHashMap<>();
        d.add(nextDescriptor).add(nextPort).add(connections).add(sockets.size()).add(listeners.size());
        for (Map.Entry<Integer, Socket> e : sockets.entrySet()) {
            d.add(e.getKey());
            state(e.getValue(), met, d);
        }
        for (Map.Entry<Integer, Socket> e : listeners.entrySet()) {
            d.add(e.getKey());
            state(e.getValue(), met, d);
        }
    }

    private void state(Socket s, java.util.IdentityHashMap<Object, Integer> met, nz.rd.determino.interp.Digest d) {
        if (s == null) {
            d.add(-1);
            return;
        }
        Integer seen = met.putIfAbsent(s, met.size());
        if (seen != null) {
            d.add(-2).add(seen);
            return;
        }
        d.add(s.port).add(s.peerPort).add(s.inShut).add(s.connection).add(s.waits).add(s.backlog).add(s.linger).add(s.options.toString()).add(s.told).add(s.writeFailed);
        d.add(s.got == null ? 0 : 1 + (s.got.endCameFirst ? 1 : 0) + (s.got.aborted ? 2 : 0));
        d.add(s.toAccept == null ? -1 : s.toAccept.size());
        if (s.toAccept != null) {
            for (Socket waiting : s.toAccept) {
                state(waiting, met, d);
            }
        }
        for (Direction way : new Direction[] {s.in, s.out}) {
            if (way == null) {
                d.add(-1);
                continue;
            }
            Integer before = met.putIfAbsent(way, met.size());
            if (before != null) {
                d.add(-2).add(before);
                continue;
            }
            d.add(way.queued.toByteArray()).add(way.taken).add(way.ended).add(way.readerGone).add(way.reset);
        }
    }
}
