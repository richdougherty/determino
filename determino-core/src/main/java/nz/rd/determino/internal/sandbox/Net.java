package nz.rd.determino.internal.sandbox;

import java.io.IOException;
import java.net.BindException;
import java.net.ConnectException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import nz.rd.determino.Cluster;
import nz.rd.determino.Sandbox;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.internal.engine.Op;

/**
 * TCP between nodes, engine-side: no guest code and no guest monitor. Closing with data unread, or data arriving
 * for a closed socket, resets the connection, as TCP does. A connection is two endpoints and a
 * {@link Pipe} each way, an agent whose step delivers the oldest chunk of bytes in flight (eager: usually at once;
 * held back, it is latency; across a cut link it waits for the link to heal, as TCP retransmits). A read returns
 * what has arrived, or, as a {@code Resolve} departure, less of it: TCP promises no more. A listener is a host and
 * port with a backlog. A node killed closes its connections (the operating system sends FIN: its peers read the
 * end of the stream); a host that loses power sends nothing, and its peers wait.
 *
 * <p>Hosts: a name is a node's name (its host's address) or a host's own; {@code localhost}, a wildcard or a
 * loopback address is the calling node's host. Nothing here ever reaches the host JVM's network or resolver.
 *
 * <p>Guest code reaches this through {@code determino.replace.java.net.Socket} and {@code ServerSocket}, which
 * stand in for the JDK's, by way of {@link SocketsRt}.
 */
final class Net {
    private final Machine machine;

    Net(Machine machine) {
        this.machine = machine;
    }

    /** One end of a connection. */
    final class Endpoint {
        final int id;
        final String name;
        final Nodes.Node node;
        final int localPort;
        final String remoteHost;
        final int remotePort;
        Endpoint peer;
        Pipe out;
        final ArrayDeque<byte[]> in = new ArrayDeque<>();
        /** The peer's FIN has arrived: once {@link #in} is empty, reads see the end of the stream. */
        boolean eof;
        /** The peer's RST has arrived: what was queued is discarded, reads throw, writes fail. */
        boolean reset;

        boolean resetSent;
        boolean closed;
        /** Its host lost power with it open: data for it goes unanswered until the host is back. */
        boolean powerLost;

        boolean outputShut;
        boolean inputShut;

        Endpoint(String name, Nodes.Node node, int localPort, String remoteHost, int remotePort) {
            this.id = endpoints.size();
            this.name = name;
            this.node = node;
            this.localPort = localPort;
            this.remoteHost = remoteHost;
            this.remotePort = remotePort;
            endpoints.add(this);
        }

        int available() {
            int n = 0;
            for (byte[] b : in) {
                n += b.length;
            }
            return n;
        }

        /** What this end has sent that its peer hasn't read: in flight, and arrived unread. */
        int buffered() {
            int n = peer.available();
            for (byte[] b : out.chunks) {
                n += b.length;
            }
            return n;
        }

        /** How many more bytes this end may send now (Integer.MAX_VALUE: no limit). */
        int room() {
            int capacity = machine.config.options().netCapacity();
            return capacity <= 0 ? Integer.MAX_VALUE : Math.max(0, capacity - buffered());
        }
    }

    /** A chunk standing for the sender's FIN. */
    private static final byte[] FIN = new byte[0];
    /** A chunk standing for the sender's RST. */
    private static final byte[] RST = new byte[0];

    /** One direction of a connection: an agent delivering what is in flight, in order. */
    private final class Pipe extends Engine.Internal {
        final Endpoint from;
        final Endpoint to;
        final ArrayDeque<byte[]> chunks = new ArrayDeque<>();
        /** When each chunk in flight arrives, in step with {@link #chunks} (never earlier than the one before). */
        final ArrayDeque<Long> arrives = new ArrayDeque<>();

        void send(Ctx ctx, byte[] chunk) {
            long latency = machine.config.options().latencyMin();
            long max = machine.config.options().latencyMax();
            if (max > latency) {
                List<String> options = List.of(latency + " ms", (latency + max) / 2 + " ms", max + " ms");
                // Mostly quick, now and then slow: a random oracle's weights; a search tries each.
                int pick =
                        ctx.chooseWeighted("how long bytes to " + to.name + " take", options, List.of(0.7, 0.2, 0.1));
                latency = pick == 0 ? latency : pick == 1 ? (latency + max) / 2 : max;
            }
            long at = machine.engine().now() + latency * 1_000_000;
            Long last = arrives.peekLast();
            arrives.add(last == null ? at : Math.max(last, at));
            chunks.add(chunk);
        }

        @Override
        protected long due() {
            Long next = arrives.peek();
            return next == null
                    ? Engine.NEVER
                    : Math.max(next, machine.world.links.healsAt(from.node.name, to.node.name));
        }

        Pipe(Endpoint from, Endpoint to) {
            super("pipe " + from.name + ">" + to.name, Engine.Rank.EAGER);
            this.from = from;
            this.to = to;
        }

        @Override
        protected Op pending() {
            return Op.change("deliver to", to.name);
        }

        @Override
        protected boolean enabled() {
            return !chunks.isEmpty()
                    && !machine.world.links.isCut(from.node.name, to.node.name)
                    && machine.engine().now() >= arrives.peek();
        }

        @Override
        protected void step(Engine.Spi e) {
            byte[] c = chunks.poll();
            arrives.poll();
            if (!to.node.alive && to.powerLost && !hostUp(to.node)) {
                return; // Its host is down: nothing answers. A killed process's host, or one back up, resets.
            }
            if (to.closed) {
                // Data for a socket that was closed: its host answers with a reset.
                if (c != FIN && c != RST && !to.resetSent) {
                    to.resetSent = true;
                    Long last = to.out.arrives.peekLast();
                    to.out.arrives.add(
                            Math.max(last == null ? 0 : last, machine.engine().now()));
                    to.out.chunks.add(RST);
                }
                return;
            }
            if (c == FIN) {
                to.eof = true;
            } else if (c == RST) {
                // What has arrived stays readable, as on Linux: reads take it, then see the reset.
                to.reset = true;
            } else {
                to.in.add(c);
            }
        }
    }

    private final class Listener {
        final int id;
        final String host;
        final int port;
        final Nodes.Node node;
        final ArrayDeque<Endpoint> backlog = new ArrayDeque<>();
        boolean closed;

        Listener(String host, int port, Nodes.Node node) {
            this.id = listenerList.size();
            this.host = host;
            this.port = port;
            this.node = node;
            listenerList.add(this);
        }

        String name() {
            return "listener " + host + ":" + port;
        }
    }

    private final List<Endpoint> endpoints = new ArrayList<>();
    private final List<Listener> listenerList = new ArrayList<>();
    private final Map<String, Listener> listeners = new HashMap<>();
    private final Map<String, Integer> nextPort = new HashMap<>();
    private int connections;

    /**
     * How long a connect with no timeout of its own waits for a host that drops SYNs before the operating system
     * gives up: Linux's, with its six SYN retries.
     */
    static final long SYN_RETRIES_MILLIS = 127_000;

    /**
     * Whether nothing answers {@code host}: an address in 240.0.0.0/4, the class E block the RFCs reserve and no
     * host has. A SYN to it is dropped, as to a host behind a firewall: the connect waits as a JVM's does, for the
     * socket's own timeout, or for the operating system's.
     */
    static boolean dropsSyns(String host) {
        if (!host.startsWith("24") && !host.startsWith("25")) {
            return false;
        }
        String[] parts = host.split("\\.");
        if (parts.length != 4) {
            return false;
        }
        try {
            int first = Integer.parseInt(parts[0]);
            return first >= 240 && Arrays.stream(parts).allMatch(p -> Integer.parseInt(p) <= 255);
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /**
     * A connect to a host that drops SYNs: until the socket's timeout, then {@code SocketTimeoutException}, or, with
     * none, the operating system's, then {@code ConnectException}.
     */
    private void connectNowhere(
            Ctx ctx, String self, String target, String host, int port, int timeoutMillis, long deadline)
            throws IOException {
        boolean own = timeoutMillis != 0;
        machine.step(ctx, Op.use("connect to", target).using(Op.TIME));
        if (!own) {
            deadline = ctx.afterMillis(SYN_RETRIES_MILLIS);
        }
        ctx.await(Time.timed(Op.use("connect to", target).changing(self), deadline), () -> interrupts(ctx), deadline);
        throwIfInterrupted(ctx);
        if (own) {
            throw new SocketTimeoutException("Connect timed out");
        }
        // As Linux says it (ETIMEDOUT), once its SYN retries are spent: the JDK adds no host or port by default.
        throw new ConnectException("Connection timed out");
    }

    /** A host as given, or the calling node's for {@code localhost}, a wildcard or loopback; a node's name is its host. */
    String host(Ctx ctx, String given) {
        if (given == null
                || given.isEmpty()
                || given.equals("localhost")
                || given.equals("0.0.0.0")
                || given.equals("::")
                || given.startsWith("127.")
                || given.equals("::1")
                || given.equals("0:0:0:0:0:0:0:1")) {
            return machine.world.nodes.node(ctx).host;
        }
        Nodes.Node n = machine.world.nodes.nodeOrNull(given);
        return n != null ? n.host : given;
    }

    /** The ports a system gives out by itself, 49152 to 65535: in turn, from the first again after the last. */
    private static final int FIRST_PORT = 49152;

    private static final int PORTS = 65536 - FIRST_PORT;

    /** The next port no socket of the host listens on or is bound to. */
    private int ephemeral(String host) {
        for (int i = 0; i < PORTS; i++) {
            int p = FIRST_PORT + (nextPort.merge(host, 1, Integer::sum) - 1) % PORTS;
            Listener l = listeners.get(host + ":" + p);
            UdpSocket u = udpBound.get(host + ":" + p);
            if ((l == null || l.closed || !l.node.alive) && (u == null || u.closed || !u.node.alive)) {
                return p;
            }
        }
        return FIRST_PORT; // All in use: refused as a port in use is.
    }

    /** What giving out a port touches: which of two sockets gets which can be seen. */
    private static String portsOf(String host) {
        return "ports of " + host;
    }

    /**
     * The network's own synchronisation, under a memory model: what a thread did before a network operation (a
     * send, a wakeup, a registration) happens before what a thread does after one (a receive, a select's return).
     * Real JVMs give it (the JDK's channels and selectors take locks, and the system calls under them are full
     * fences). Coarser than the letter, never a false bug.
     */
    private final Object sync = "the network";

    private void sync(Ctx ctx) {
        machine.networkSync(ctx, sync);
    }

    /** When a call that begins now gives up, the time read in a step of its own; never, if {@code timeoutMillis} is 0. */
    private long deadline(Ctx ctx, int timeoutMillis) {
        if (timeoutMillis <= 0) {
            return Engine.NEVER;
        }
        machine.step(ctx, Op.use("read the time", Op.TIME));
        return ctx.afterMillis(timeoutMillis);
    }

    // ---- listening ----

    int listen(Ctx ctx, String self, String bindHost, int port) throws IOException {
        Nodes.Node me = machine.world.nodes.node(ctx);
        String host = me.host;
        machine.step(
                ctx,
                Op.change("listen", port == 0 ? portsOf(host) : "listener " + host + ":" + port)
                        .changing(self));
        int p = port == 0 ? ephemeral(host) : port;
        if (port == 0) {
            machine.engine().unseen(Op.change("listen", "listener " + host + ":" + p));
        }
        Listener existing = listeners.get(host + ":" + p);
        if (existing != null && !existing.closed && existing.node.alive) {
            throw new BindException("Address already in use (" + host + ":" + p + ")");
        }
        Listener l = new Listener(host, p, me);
        listeners.put(host + ":" + p, l);
        sync(ctx);
        return l.id;
    }

    int listenerPort(int id) {
        return listenerList.get(id).port;
    }

    String listenerHost(int id) {
        return listenerList.get(id).host;
    }

    int accept(Ctx ctx, int id, int timeoutMillis) throws IOException {
        Listener l = listenerList.get(id);
        if (l.closed && found(ctx)) {
            throw new SocketException("Socket is closed");
        }
        long deadline = deadline(ctx, timeoutMillis);
        if (!ctx.await(
                Time.timed(Op.change("accept", l.name()), deadline),
                () -> !l.backlog.isEmpty() || l.closed || interrupts(ctx),
                deadline)) {
            throw new SocketTimeoutException("Accept timed out");
        }
        throwIfInterrupted(ctx);
        if (l.backlog.isEmpty()) {
            throw new SocketException("Socket closed");
        }
        sync(ctx);
        return l.backlog.poll().id;
    }

    void closeListener(Ctx ctx, String self, int id) {
        Listener l = listenerList.get(id);
        if (l.closed) {
            return;
        }
        machine.step(ctx, Op.change("close", l.name()).changing(self));
        if (l.closed) {
            return; // By another thread, as this one came to it.
        }
        l.closed = true;
        listeners.remove(l.host + ":" + l.port, l);
        // What it had not accepted is reset, as Linux does it.
        for (Endpoint e : l.backlog) {
            e.closed = true;
            e.in.clear();
            e.outputShut = true;
            e.resetSent = true;
            e.out.send(ctx, RST);
        }
        l.backlog.clear();
    }

    // ---- connecting ----

    int connect(Ctx ctx, String self, String given, int port, int timeoutMillis) throws IOException {
        if (SocketsRt.unresolvable(given)) {
            // An InetSocketAddress left unresolved, or a host the run's resolver refuses: as a JVM's connect.
            throw new java.net.UnknownHostException(given);
        }
        Nodes.Node me = machine.world.nodes.node(ctx);
        String host = host(ctx, given);
        long deadline = deadline(ctx, timeoutMillis);
        String target = "listener " + host + ":" + port;
        if (dropsSyns(host)) {
            connectNowhere(ctx, self, target, host, port, timeoutMillis, deadline);
        }
        Listener found = listeners.get(host + ":" + port);
        if (found != null && found.node.alive && !found.closed && machine.world.links.isCut(me.name, found.node.name)) {
            // The SYN can't cross: it waits for the link, or the timeout.
            while (machine.world.links.isCut(me.name, found.node.name)) {
                long heals = machine.world.links.healsAt(me.name, found.node.name);
                long until = heals == 0 ? deadline : Math.min(heals, deadline); // The clock may have to go there.
                if (!ctx.await(
                                Time.timed(Op.use("connect to", target), until),
                                () -> !machine.world.links.isCut(me.name, found.node.name) || interrupts(ctx),
                                until)
                        && until == deadline) {
                    throw new SocketTimeoutException("Connect timed out");
                }
                throwIfInterrupted(ctx);
            }
        }
        machine.step(
                ctx, Op.change("connect to", target).changing(portsOf(me.host)).changing(self));
        Listener l = listeners.get(host + ":" + port);
        if (l == null || l.closed || !l.node.alive) {
            throw new ConnectException("Connection refused (" + host + ":" + port + ")");
        }
        int c = connections++;
        Endpoint client = new Endpoint("conn" + c + " client", me, ephemeral(me.host), host, port);
        Endpoint server = new Endpoint("conn" + c + " server", l.node, port, me.host, client.localPort);
        client.peer = server;
        server.peer = client;
        client.out = new Pipe(client, server);
        server.out = new Pipe(server, client);
        machine.engine().add(client.out);
        machine.engine().add(server.out);
        l.backlog.add(server);
        sync(ctx);
        return client.id;
    }

    // ---- reading and writing ----

    /**
     * What a call does that finds a socket closed or shut down and so takes no step of its own: one, or a search
     * couldn't tell that the call may as well come before the close. True.
     */
    boolean found(Ctx ctx) {
        machine.step(ctx, Op.use("find it closed", Op.ANYTHING));
        return true;
    }

    int read(Ctx ctx, int id, byte[] b, int off, int len, int timeoutMillis) throws IOException {
        Endpoint e = endpoints.get(id);
        if (e.closed && found(ctx)) {
            throw new SocketException("Socket closed");
        }
        if (len == 0) {
            return 0;
        }
        long deadline = deadline(ctx, timeoutMillis);
        if (!ctx.await(
                Time.timed(Op.change("read", e.name), deadline),
                () -> !e.in.isEmpty() || e.eof || e.reset || e.closed || e.inputShut || interrupts(ctx),
                deadline)) {
            throw new SocketTimeoutException("Read timed out");
        }
        throwIfInterrupted(ctx);
        sync(ctx);
        if (e.closed && found(ctx)) {
            throw new SocketException("Socket closed");
        }
        if (e.inputShut) {
            return -1;
        }
        if (e.in.isEmpty()) {
            if (e.eof) {
                return -1;
            }
            throw new SocketException("Connection reset");
        }
        if (resets(ctx, e, "read")) {
            throw new SocketException("Connection reset");
        }
        return take(ctx, e, b, off, len);
    }

    /** Takes what has arrived, all of it or (a departure) less, into {@code b}. */
    private int take(Ctx ctx, Endpoint e, byte[] b, int off, int len) {
        int n = Math.min(len, e.available());
        if (n > 1) {
            // TCP returns what has arrived, and may return less: the usual is all of it.
            List<String> options = List.of(n + " bytes", "1 byte", n / 2 + " bytes");
            int pick = ctx.choose(
                    "how much a read of " + e.name + " returns", n > 2 ? options : options.subList(0, 2), 0.2);
            n = pick == 1 ? 1 : pick == 2 ? n / 2 : n;
        }
        int got = 0;
        while (got < n) {
            byte[] head = e.in.peek();
            int take = Math.min(head.length, n - got);
            machine.memory.arrayFilled(ctx, "read", b, off + got, take);
            System.arraycopy(head, 0, b, off + got, take);
            got += take;
            e.in.poll();
            if (take < head.length) {
                e.in.addFirst(java.util.Arrays.copyOfRange(head, take, head.length));
            }
        }
        return n;
    }

    // ---- non-blocking, for NIO: a step, and whatever is there now ----

    /** A non-blocking read: what has arrived (or, as a departure, less), 0 if nothing has, -1 at the end. */
    int readNow(Ctx ctx, int id, byte[] b, int off, int len) throws IOException {
        Endpoint e = endpoints.get(id);
        if (e.closed && found(ctx)) {
            throw new java.nio.channels.ClosedChannelException();
        }
        machine.step(ctx, Op.change("read", e.name));
        if (e.closed) {
            throw new java.nio.channels.ClosedChannelException();
        }
        sync(ctx);
        if (e.inputShut) {
            return -1;
        }
        if (e.in.isEmpty()) {
            if (e.reset && !e.eof) {
                throw new SocketException("Connection reset");
            }
            return e.eof ? -1 : 0;
        }
        if (resets(ctx, e, "read")) {
            throw new SocketException("Connection reset");
        }
        return take(ctx, e, b, off, len);
    }

    /** A non-blocking accept: a connection's id, or -1 if none is waiting. */
    int acceptNow(Ctx ctx, int id) throws IOException {
        Listener l = listenerList.get(id);
        if (l.closed && found(ctx)) {
            throw new java.nio.channels.ClosedChannelException();
        }
        machine.step(ctx, Op.change("accept", l.name()));
        if (l.closed) {
            throw new java.nio.channels.ClosedChannelException();
        }
        sync(ctx);
        Endpoint e = l.backlog.poll();
        return e == null ? -1 : e.id;
    }

    /** Whether a read would return without waiting (data, the end, or a closed channel). Not a step: a guard's question. */
    boolean readable(int id) {
        Endpoint e = endpoints.get(id);
        return !e.in.isEmpty() || e.eof || e.reset || e.closed || e.inputShut;
    }

    /** Whether a write would take something now. */
    boolean writable(int id) {
        Endpoint e = endpoints.get(id);
        return e.closed || e.reset || e.room() > 0;
    }

    boolean acceptable(int id) {
        Listener l = listenerList.get(id);
        return !l.backlog.isEmpty() || l.closed;
    }

    /**
     * A selector's wait: until {@code ready} holds or the time comes ({@code timeoutMillis} 0: for ever; negative: not at
     * all). It may be woken by anything, so its op conflicts with every other: sound, if costly for the reduction.
     * With spurious wakeups on ({@link Sandbox#spuriousWakeups}), it may also return with nothing ready, a choice.
     *
     * @param begin what the selector notes as its select begins (its keys, and what each waits for), in a step of its
     *     own: what other threads change after it isn't seen until the next select. Null if there is nothing to note.
     */
    void select(
            Ctx ctx, Runnable begin, java.util.function.BooleanSupplier ready, long timeoutMillis, String selector) {
        if (timeoutMillis < 0) {
            machine.step(ctx, Op.change("selectNow " + selector, Op.ANYTHING));
            begin.run();
            sync(ctx);
            return;
        }
        long deadline = Engine.NEVER;
        if (begin != null) {
            machine.step(ctx, Op.change("select " + selector, Op.ANYTHING));
            deadline = timeoutMillis > 0 ? ctx.afterMillis(timeoutMillis) : Engine.NEVER;
            begin.run();
            if (ready.getAsBoolean() || machine.parking.interruptPending(ctx)) {
                machine.parking.interruptSeen(ctx);
                sync(ctx);
                return;
            }
        } else if (timeoutMillis > 0) {
            machine.step(ctx, Op.use("read the time", Op.TIME));
            deadline = ctx.afterMillis(timeoutMillis);
        }
        if (!ready.getAsBoolean() && machine.parking.spurious(ctx, "select on " + selector)) {
            // Selector.select may return 0 with no key ready and nobody having woken it (the JDK says so; epoll does).
            sync(ctx);
            return;
        }
        // An interrupt wakes it, as a wakeup would, and the status stays set (so the next select returns at once too).
        ctx.await(
                Op.change((begin == null ? "select " : "wait in select ") + selector, Op.ANYTHING),
                () -> ready.getAsBoolean() || machine.parking.interruptPending(ctx),
                deadline);
        machine.parking.interruptSeen(ctx);
        sync(ctx);
    }

    // ---- interrupts: what an InterruptibleChannel's blocking operation is woken by ----

    /** The threads in a blocking operation of an interruptible channel (not a classic socket's stream, which keeps waiting). */
    private final java.util.Set<String> interruptible = new java.util.HashSet<>();

    /** {@code ctx} goes into ({@code true}) or out of an interruptible channel's operation ({@link SocketsRt#interruptibly}). */
    void interruptible(Ctx ctx, boolean in) {
        if (in) {
            interruptible.add(ctx.id());
        } else {
            interruptible.remove(ctx.id());
        }
    }

    /** A guard's question, not a step: whether an interrupt wakes {@code ctx} from the wait it is in. */
    boolean interrupts(Ctx ctx) {
        return interruptible.contains(ctx.id()) && machine.parking.interruptPending(ctx);
    }

    /** After a wait an interrupt may have ended: the channel's operation ends, and the channel closes ({@link SocketsRt#interruptibly}). */
    void throwIfInterrupted(Ctx ctx) throws java.nio.channels.ClosedByInterruptException {
        if (interruptible.contains(ctx.id()) && machine.parking.interruptSeen(ctx)) {
            throw new java.nio.channels.ClosedByInterruptException();
        }
    }

    /** A step that may wake a selector (a wakeup, a registration): ordered against its select. */
    void touch(Ctx ctx, String what) {
        machine.step(ctx, Op.change(what, Op.ANYTHING));
        sync(ctx);
    }

    int available(Ctx ctx, int id) throws IOException {
        Endpoint e = endpoints.get(id);
        machine.step(ctx, Op.use("available", e.name));
        if (e.closed) {
            throw new SocketException("Socket closed");
        }
        return e.inputShut ? 0 : e.available();
    }

    void write(Ctx ctx, int id, byte[] b, int off, int len) throws IOException {
        Endpoint e = endpoints.get(id);
        if (e.closed && found(ctx)) {
            throw new SocketException("Socket closed");
        }
        if (e.outputShut && found(ctx)) {
            throw new SocketException("Socket output is shutdown");
        }
        if (len == 0) {
            return;
        }
        // The peer's buffer isn't touched until the pipe steps, but the write declares it: when it is made decides
        // when that can be. With a capacity, it waits for room and goes in pieces.
        int done = 0;
        while (done < len) {
            if (e.room() <= 0) {
                ctx.await(
                        Op.change("write to", e.peer.name),
                        () -> e.room() > 0 || e.reset || e.closed || !e.peer.node.alive || interrupts(ctx),
                        Engine.NEVER);
                throwIfInterrupted(ctx);
            } else {
                machine.step(ctx, Op.change("write to", e.peer.name));
            }
            if (e.closed) {
                throw new SocketException("Socket closed");
            }
            if (e.outputShut) {
                throw new SocketException("Socket output is shutdown");
            }
            if (e.reset) {
                throw new SocketException(e.eof ? "Broken pipe" : "Connection reset by peer");
            }
            int n = Math.min(len - done, e.room());
            if (n <= 0) {
                return; // Its peer's process is gone: the rest goes nowhere.
            }
            if (resets(ctx, e, "write")) {
                throw new SocketException("Connection reset");
            }
            mayCut(ctx, e);
            machine.memory.arrayRead(ctx, "write", b, off + done, n);
            e.out.send(ctx, java.util.Arrays.copyOfRange(b, off + done, off + done + n));
            done += n;
        }
        sync(ctx);
    }

    /**
     * A non-blocking write: all of it (the usual), or, as a departure, only part, as a send buffer that is full may
     * take. What isn't taken is the caller's to write again.
     */
    int writeNow(Ctx ctx, int id, byte[] b, int off, int len) throws IOException {
        Endpoint e = endpoints.get(id);
        if (e.closed && found(ctx)) {
            throw new java.nio.channels.ClosedChannelException();
        }
        if (e.outputShut && found(ctx)) {
            throw new java.nio.channels.ClosedChannelException();
        }
        if (len == 0) {
            return 0;
        }
        machine.step(ctx, Op.change("write to", e.peer.name));
        if (e.closed || e.outputShut) {
            throw new java.nio.channels.ClosedChannelException();
        }
        int n = Math.min(len, e.room());
        if (n > 1
                && ctx.choose(
                                "how much a non-blocking write to " + e.peer.name + " takes",
                                List.of(n + " bytes", n / 2 + " bytes"),
                                0.2)
                        == 1) {
            n = n / 2;
        }
        if (n == 0) {
            return 0; // Full.
        }
        if (e.reset) {
            throw new SocketException(e.eof ? "Broken pipe" : "Connection reset by peer");
        }
        if (resets(ctx, e, "write")) {
            throw new SocketException("Connection reset");
        }
        mayCut(ctx, e);
        e.out.send(ctx, java.util.Arrays.copyOfRange(b, off, off + n));
        sync(ctx);
        return n;
    }

    /** False if it was closed or shut down already. */
    boolean shutdownOutput(Ctx ctx, String self, int id) {
        Endpoint e = endpoints.get(id);
        machine.step(ctx, Op.change("shut down output to", e.peer.name).changing(self));
        if (e.closed || e.outputShut) {
            return false;
        }
        sync(ctx);
        e.outputShut = true;
        e.out.send(ctx, FIN);
        return true;
    }

    /** Reads see the end from now on, one that waits too. False if it was closed or shut down already. */
    boolean shutdownInput(Ctx ctx, String self, int id) {
        Endpoint e = endpoints.get(id);
        machine.step(ctx, Op.change("shut down input of", e.name).changing(self));
        if (e.closed || e.inputShut) {
            return false;
        }
        e.inputShut = true;
        return true;
    }

    /**
     * Before a call that looks at whether a socket is open and at an option of its, or ({@code sets}) sets one. The likes
     * of {@code isClosed} are steps on the socket's object ({@link SocketsRt#asks}): it may have no connection yet.
     */
    void option(Ctx ctx, String self, int id, boolean sets) {
        option(ctx, self, endpoints.get(id).name, sets);
    }

    void listenerOption(Ctx ctx, String self, int id, boolean sets) {
        option(ctx, self, listenerList.get(id).name(), sets);
    }

    void udpOption(Ctx ctx, String self, int id, boolean sets) {
        option(ctx, self, udpSockets.get(id).name(), sets);
    }

    private void option(Ctx ctx, String self, String socket, boolean sets) {
        machine.step(ctx, sets ? Op.change("set up", socket).changing(self) : Op.use("look at", socket));
    }

    /**
     * Closes an end of a connection. With data unread or no {@code linger} (0), TCP resets the connection rather than ending
     * it. {@code shuts}: as the JDK closes a {@code Socket}, and a channel that a selector has: unless it has no linger, it
     * shuts its output down first, so that its peer reads the end, whatever comes after.
     */
    void close(Ctx ctx, String self, int id, int linger, boolean shuts) {
        Endpoint e = endpoints.get(id);
        if (e.closed) {
            return;
        }
        machine.step(ctx, Op.change("close", e.peer.name).changing(e.name).changing(self));
        sync(ctx);
        if (e.closed) {
            return; // By another thread, as this one came to it.
        }
        e.closed = true;
        boolean unread = !e.in.isEmpty();
        e.in.clear();
        if (unread || linger == 0) {
            if (shuts && linger != 0 && !e.outputShut) {
                e.out.send(ctx, FIN);
            }
            // Linux discards what this end hadn't yet sent, its end included. Whether that was any of what is still in
            // flight depends on timing: usually it had
            // gone; as a departure, the reset overtakes it.
            if (!e.out.chunks.isEmpty()
                    && ctx.choose(
                                    "whether the reset from " + e.name + " overtakes what it had written",
                                    List.of("what was written arrives first", "the reset overtakes it"),
                                    0.2)
                            == 1) {
                e.out.chunks.clear();
                e.out.arrives.clear();
            }
            e.out.send(ctx, RST);
            e.resetSent = true;
            e.outputShut = true;
        } else if (!e.outputShut) {
            e.outputShut = true;
            e.out.send(ctx, FIN);
        }
    }

    Endpoint endpoint(int id) {
        return endpoints.get(id);
    }

    // ---- UDP: each datagram an agent of its own, so the schedule can reorder them ----

    record Packet(byte[] data, String fromHost, int fromPort) {}

    final class UdpSocket {
        final int id;
        final Nodes.Node node;
        final String host;
        final int port;
        final ArrayDeque<Packet> inbox = new ArrayDeque<>();
        boolean closed;

        /** Where it is connected, or null. */
        private String peerHost;

        private int peerPort;

        /** Whether it gets {@code p}: connected, only from there. */
        boolean from(Packet p) {
            return peerHost == null || peerHost.equals(p.fromHost()) && peerPort == p.fromPort();
        }

        UdpSocket(Nodes.Node node, String host, int port) {
            this.id = udpSockets.size();
            this.node = node;
            this.host = host;
            this.port = port;
            udpSockets.add(this);
        }

        String name() {
            return "udp " + host + ":" + port;
        }
    }

    /** One datagram on the wire: delivered when its step comes, if anyone is bound there and no cut is between. */
    private final class Datagram extends Engine.Internal {
        final Nodes.Node from;
        final String toHost;
        final int toPort;
        final Packet packet;
        final long arrives;
        boolean done;

        Datagram(Nodes.Node from, String toHost, int toPort, Packet packet, long arrives, int n) {
            super("datagram " + n + " to " + toHost + ":" + toPort, Engine.Rank.EAGER);
            this.from = from;
            this.toHost = toHost;
            this.toPort = toPort;
            this.packet = packet;
            this.arrives = arrives;
        }

        @Override
        protected Op pending() {
            return Op.change("deliver to", "udp " + toHost + ":" + toPort);
        }

        @Override
        protected boolean enabled() {
            return !done && machine.engine().now() >= arrives;
        }

        @Override
        protected boolean over() {
            return done;
        }

        @Override
        protected long due() {
            return done ? Engine.NEVER : arrives;
        }

        @Override
        protected void step(Engine.Spi e) {
            done = true;
            UdpSocket to = udpBound.get(toHost + ":" + toPort);
            if (to == null || to.closed || !to.node.alive || machine.world.links.isCut(from.name, to.node.name)) {
                return; // Nobody there, or no way there: UDP drops it.
            }
            if (to.from(packet)) {
                to.inbox.add(packet);
            }
        }
    }

    private final List<UdpSocket> udpSockets = new ArrayList<>();
    private final Map<String, UdpSocket> udpBound = new HashMap<>();
    private int datagrams;

    int udpBind(Ctx ctx, String self, int port) throws IOException {
        Nodes.Node me = machine.world.nodes.node(ctx);
        machine.step(
                ctx,
                Op.change("bind", port == 0 ? portsOf(me.host) : "udp " + me.host + ":" + port)
                        .changing(self));
        int p = port == 0 ? ephemeral(me.host) : port;
        if (port == 0) {
            machine.engine().unseen(Op.change("bind", "udp " + me.host + ":" + p));
        }
        UdpSocket existing = udpBound.get(me.host + ":" + p);
        if (existing != null && !existing.closed && existing.node.alive) {
            throw new BindException("Address already in use (" + me.host + ":" + p + ")");
        }
        UdpSocket s = new UdpSocket(me, me.host, p);
        udpBound.put(me.host + ":" + p, s);
        sync(ctx);
        return s.id;
    }

    /**
     * Connects a socket to {@code given:port}, or with null disconnects it: connected, it gets only what comes from
     * there, and what is here already from elsewhere goes.
     */
    void udpConnect(Ctx ctx, String self, int id, String given, int port) throws IOException {
        UdpSocket s = udpSockets.get(id);
        String host = given == null ? null : host(ctx, given);
        machine.step(
                ctx,
                Op.change(given == null ? "disconnect" : "connect", s.name()).changing(self));
        s.peerHost = host;
        s.peerPort = port;
        s.inbox.removeIf(p -> !s.from(p));
    }

    int udpPort(int id) {
        return udpSockets.get(id).port;
    }

    String udpHost(int id) {
        return udpSockets.get(id).host;
    }

    /** A datagram: lost, or delivered once or twice, each a choice; each copy an agent, arriving after the latency. */
    void udpSend(Ctx ctx, int id, byte[] data, String given, int port) throws IOException {
        UdpSocket s = udpSockets.get(id);
        if (s.closed && found(ctx)) {
            throw new SocketException("Socket closed");
        }
        String host = host(ctx, given);
        machine.step(ctx, Op.change("send to", "udp " + host + ":" + port).using(s.name()));
        if (s.closed) {
            throw new SocketException("Socket closed");
        }
        sync(ctx);
        if (machine.config.options().datagramLoss() > 0
                && ctx.choose(
                                "a datagram to " + host + ":" + port,
                                List.of("delivered", "lost"),
                                machine.config.options().datagramLoss())
                        == 1) {
            return;
        }
        int copies = machine.config.options().datagramDuplication() > 0
                        && ctx.choose(
                                        "a datagram to " + host + ":" + port,
                                        List.of("once", "twice"),
                                        machine.config.options().datagramDuplication())
                                == 1
                ? 2
                : 1;
        for (int i = 0; i < copies; i++) {
            long latency = machine.config.options().latencyMin();
            long max = machine.config.options().latencyMax();
            if (max > latency) {
                int pick = ctx.choose(
                        "how long a datagram to " + host + ":" + port + " takes",
                        List.of(latency + " ms", max + " ms"),
                        0.3);
                latency = pick == 0 ? latency : max;
            }
            Packet packet = new Packet(data.clone(), s.host, s.port);
            machine.engine()
                    .add(new Datagram(
                            s.node, host, port, packet, machine.engine().now() + latency * 1_000_000, datagrams++));
        }
    }

    Packet udpReceive(Ctx ctx, int id, int timeoutMillis) throws IOException {
        UdpSocket s = udpSockets.get(id);
        if (s.closed && found(ctx)) {
            throw new SocketException("Socket closed");
        }
        long deadline = deadline(ctx, timeoutMillis);
        if (!ctx.await(
                Time.timed(Op.change("receive", s.name()), deadline),
                () -> !s.inbox.isEmpty() || s.closed || interrupts(ctx),
                deadline)) {
            throw new SocketTimeoutException("Receive timed out");
        }
        throwIfInterrupted(ctx);
        if (s.closed && found(ctx)) {
            throw new SocketException("Socket closed");
        }
        sync(ctx);
        return s.inbox.poll();
    }

    /** A datagram if one is there, else null: a non-blocking channel's receive. */
    Packet udpReceiveNow(Ctx ctx, int id) throws IOException {
        UdpSocket s = udpSockets.get(id);
        if (s.closed && found(ctx)) {
            throw new SocketException("Socket closed");
        }
        machine.step(ctx, Op.change("receive", s.name()));
        if (s.closed) {
            throw new SocketException("Socket closed");
        }
        if (s.inbox.isEmpty()) {
            return null;
        }
        sync(ctx);
        return s.inbox.poll();
    }

    /** Not a step: whether a receive would not wait (a selector's guard). */
    boolean udpReadable(int id) {
        UdpSocket s = udpSockets.get(id);
        return s.closed || !s.inbox.isEmpty();
    }

    void udpClose(Ctx ctx, String self, int id) {
        UdpSocket s = udpSockets.get(id);
        if (s.closed) {
            return;
        }
        machine.step(ctx, Op.change("close", s.name()).changing(self));
        if (s.closed) {
            return; // By another thread, as this one came to it.
        }
        s.closed = true;
        udpBound.remove(s.host + ":" + s.port, s);
    }

    // ---- dying ----

    /** Whether a process on {@code n}'s host is alive: the host has power, or has it again. */
    private boolean hostUp(Nodes.Node n) {
        for (Nodes.Node other : machine.world.nodes.byName.values()) {
            if (other.alive && other.host.equals(n.host)) {
                return true;
            }
        }
        return false;
    }

    /**
     * A node's process ends: its listeners go, and its connections close, the operating system sending each a FIN,
     * unless the host lost {@code power}, when nothing is sent, nor what was still in flight from it.
     */
    void died(Nodes.Node n, boolean power) {
        for (UdpSocket u : udpSockets) {
            if (u.node == n && !u.closed) {
                u.closed = true;
                udpBound.remove(u.host + ":" + u.port, u);
            }
        }
        for (Listener l : listenerList) {
            if (l.node == n && !l.closed) {
                l.closed = true;
                listeners.remove(l.host + ":" + l.port, l);
            }
        }
        for (Endpoint e : endpoints) {
            if (e.node != n || e.closed) {
                continue;
            }
            e.closed = true;
            e.powerLost = power;
            e.in.clear();
            if (power) {
                e.out.chunks.clear();
                e.out.arrives.clear();
            } else if (!e.outputShut) {
                e.outputShut = true;
                Long last = e.out.arrives.peekLast();
                e.out.arrives.add(
                        Math.max(last == null ? 0 : last, machine.engine().now()));
                e.out.chunks.add(FIN);
            }
        }
    }

    /**
     * Whether the connection resets here, both ways, as a middlebox or a peer's crash and restart may reset it: a
     * {@code Resolve} choice at each read that has data and each write, under {@link Sandbox#networkResets}. A reset
     * discards what is in flight and unread at both ends; each end's next read or write throws.
     */
    private boolean resets(Ctx ctx, Endpoint e, String at) {
        if (machine.config.options().netResets() <= 0
                || e.peer == null
                || ctx.choose(
                                "whether " + e.name + " resets at a " + at,
                                List.of("no reset", "reset"),
                                machine.config.options().netResets())
                        == 0) {
            return false;
        }
        machine.step(ctx, Op.change("reset " + e.name, Op.ANYTHING)); // Wakes whoever waits on either end.
        for (Endpoint end : List.of(e, e.peer)) {
            end.reset = true;
            end.in.clear();
            end.out.chunks.clear();
            end.out.arrives.clear();
        }
        return true;
    }

    /**
     * At a write between two nodes, under {@link Cluster#networkPartitions}: whether the link between them is cut
     * now, and for how long, each a {@code Resolve} choice. Bytes wait for it to heal (TCP retransmits: late, not lost).
     */
    private void mayCut(Ctx ctx, Endpoint e) {
        List<Long> millis = machine.config.options().partitionMillis();
        if (machine.config.options().partitions() <= 0
                || e.peer == null
                || e.node == e.peer.node
                || machine.world.links.isCut(e.node.name, e.peer.node.name)
                || ctx.choose(
                                "whether the link " + e.node.name + "-" + e.peer.node.name + " is cut",
                                List.of("intact", "cut"),
                                machine.config.options().partitions())
                        == 0) {
            return;
        }
        int pick = millis.size() == 1
                ? 0
                : ctx.choose(
                        "how long the link " + e.node.name + "-" + e.peer.node.name + " stays cut",
                        millis.stream().map(m -> m + " ms").toList(),
                        (millis.size() - 1.0) / millis.size());
        machine.world.links.cutFor(ctx, e.node.name, e.peer.node.name, millis.get(pick));
    }

    /** A host crashes ({@code Guest.kill}, {@code Guest.powerOff}): its connections reset at once, both ways. */
    void reset(Nodes.Node n) {
        for (Endpoint e : endpoints) {
            if (e.node != n || e.closed) {
                continue;
            }
            e.closed = true;
            e.in.clear();
            e.out.chunks.clear();
            e.out.arrives.clear();
            if (e.peer != null && !e.peer.closed) {
                e.peer.reset = true;
            }
        }
        died(n, true);
    }
}
