package nz.rd.determino.world;

import java.io.ByteArrayOutputStream;
import java.io.UncheckedIOException;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * A server that the test plays ({@link World#server(int)}): the program under test connects to it, and handlers of the test
 * decide what each connection receives, and when:
 *
 * <pre>{@code
 * Server server = world.server(6379).onData((connection, data) -> connection.send("+OK\r\n"));
 * Machine jvm = world.java("classes", "Main").arguments(server.address(), "6379").start();
 * world.run().go();
 * }</pre>
 *
 * <p>The server is a process of the world that waits for connections and data. When something arrives, a run wakes it
 * before any time goes by, calls the handlers, and continues.
 *
 * <p>A copy of the world has the server with its connections and logs ({@link #on}), and calls the same handlers. State that
 * the handlers keep themselves is shared by all copies: keep it for each {@link Connection#server}, or look at the logs.
 */
public final class Server {
    /** Of what a connection received or sent, one piece. */
    public record Message(boolean received, byte[] data) {
        /** The bytes as UTF-8. */
        public String text() {
            return new String(data, StandardCharsets.UTF_8);
        }

        @Override
        public String toString() {
            return (received ? "<- " : "-> ") + '"' + Exchange.shown(data) + '"';
        }
    }

    /** A connection that the server accepted. */
    public static final class Connection {
        private final Server server;
        private final ScriptedProcess.OpenFile socket;
        private final int number;
        private final List<Message> log = new ArrayList<>();
        private final List<byte[]> held = new ArrayList<>();
        private final List<Delayed> delayed = new ArrayList<>();
        private final ByteArrayOutputStream unread = new ByteArrayOutputStream();
        private boolean holding;
        /** Of a {@link Recording}: the exchange that comes next, and the requests that arrived for it. */
        private int exchange;
        private int requests;
        private boolean open = true;
        /** Nothing that is sent from now on arrives: a reply was dropped. */
        private boolean silent;

        private Connection(Server server, ScriptedProcess.OpenFile socket, int number) {
            this.server = server;
            this.socket = socket;
            this.number = number;
        }

        /**
         * Sends these bytes, or keeps them back while {@link #hold} is on.
         *
         * @throws UncheckedIOException if the connection is closed
         */
        public void send(byte[] data) {
            if (holding) {
                held.add(data.clone());
            } else {
                write(data.clone());
            }
        }

        /**
         * Sends after this much time on the server's monotonic clock, as a server that takes that long to answer. Meanwhile it is one
         * of {@link World#pendingEvents}, and the server does whatever else comes. It is not sent if the connection is closed by
         * then.
         */
        public void send(byte[] data, Duration delay) {
            if (delay.isNegative()) {
                throw new IllegalArgumentException(delay + ": a reply cannot be sent in the past");
            }
            if (delay.isZero()) {
                send(data);
            } else {
                delayed.add(new Delayed(server.now() + delay.toNanos(), data.clone()));
                server.waitAgain();
            }
        }

        /** The same with a text, as UTF-8. */
        public void send(String text, Duration delay) {
            send(text.getBytes(StandardCharsets.UTF_8), delay);
        }

        /** The same with a text, as UTF-8. */
        public void send(String text) {
            send(text.getBytes(StandardCharsets.UTF_8));
        }

        /** Keeps back what is sent from now on, until {@link #release()}, or no longer keeps it back. */
        public void hold(boolean on) {
            holding = on;
        }

        /** Sends everything that was kept back. */
        public void release() {
            release(held.size());
        }

        /** Sends the first {@code count} replies that were kept back. */
        public void release(int count) {
            for (int i = 0; i < count && !held.isEmpty(); i++) {
                write(held.remove(0));
            }
        }

        /** The replies that are kept back, the oldest first. */
        public List<byte[]> held() {
            return List.copyOf(held);
        }

        /** What arrived and {@link #consume} has not removed, for a handler that waits for a whole message. */
        public byte[] unread() {
            return unread.toByteArray();
        }

        /** Removes the first {@code count} bytes of {@link #unread}, and returns them. */
        public byte[] consume(int count) {
            byte[] all = unread.toByteArray();
            if (count < 0 || count > all.length) {
                throw new IllegalArgumentException("cannot consume " + count + " bytes: " + all.length + " are unread");
            }
            unread.reset();
            unread.write(all, count, all.length - count);
            return Arrays.copyOf(all, count);
        }

        private void replay(Recording recording, int holdFrom) {
            while (exchange < recording.exchanges.size() && requests >= recording.exchanges.get(exchange).requests()) {
                Recording.Exchanged next = recording.exchanges.get(exchange);
                if (exchange >= holdFrom) {
                    hold(true);
                    next.replies().forEach(this::send);
                } else {
                    ByteArrayOutputStream all = new ByteArrayOutputStream();
                    next.replies().forEach(all::writeBytes);
                    send(all.toByteArray());
                }
                requests -= next.requests();
                exchange++;
            }
        }

        /** Closes the server's end. The program reads the end of the stream. */
        public void close() {
            if (open) {
                server.process.act(ScriptedProcess.Act.close(socket));
                open = false;
            }
        }

        /** Whether neither end has closed the connection, as far as the server has read. */
        public boolean isOpen() {
            return open;
        }

        /** Everything that was received and sent, in order. */
        public List<Message> log() {
            return List.copyOf(log);
        }

        /** The first connection that the server accepted has number 0. */
        public int number() {
            return number;
        }

        public Server server() {
            return server;
        }

        /** The connection itself, for what the methods here do not do, such as {@link ScriptedProcess.Act#shutdownOutput}. */
        public ScriptedProcess.OpenFile socket() {
            return socket;
        }

        /**
         * What the program may be waiting for on this connection, in words: replies that are kept back, or none to what it sent
         * last. Empty if the server sent last, or the connection is closed.
         */
        public Optional<String> pendingReply() {
            if (!open) {
                return Optional.empty();
            }
            if (!held.isEmpty()) {
                return Optional.of("holds " + held.size() + (held.size() == 1 ? " reply" : " replies") + " until `release`");
            }
            if (log.isEmpty() || !log.get(log.size() - 1).received()) {
                return Optional.empty();
            }
            byte[] last = log.get(log.size() - 1).data();
            return Optional.of("has not replied to " + shown(last));
        }

        /**
         * Shows whether the program depends on how data is divided into TCP segments. Runs {@code outcome} with the data sent in one
         * piece, then once for each place to cut it, where the program reads the first part before the rest is sent, and once with
         * every byte by itself. Each run starts from a copy of the world as it is now, and the world itself does not move.
         *
         * <pre>{@code
         * Splits<String> splits = connection.eachSplit("PING\r\n".getBytes(), w -> outputOf(w));
         * assertEquals(List.of(), splits.different(), splits.toString());
         * }</pre>
         *
         * @param outcome runs the world that it is given and returns what a user would notice. {@link #on(World)} is this connection in
         *     that world. What it throws in a run with divided data counts as an outcome
         */
        public <O> Splits<O> eachSplit(byte[] data, Function<? super World, ? extends O> outcome) {
            return eachSplit(data, outcome, 1);
        }

        /**
         * The same with up to {@code cuts} cuts in each run, only at these places if there are any, as offsets in bytes. The number
         * of runs grows quickly: 10 bytes have 36 pairs of places, and 100 have 4,851.
         */
        public <O> Splits<O> eachSplit(byte[] data, Function<? super World, ? extends O> outcome, int cuts, int... places) {
            if (cuts < 1) {
                throw new IllegalArgumentException("cuts=" + cuts + ": at least 1");
            }
            return Splits.of(server.world, (w, part) -> on(w).send(part), w -> on(w).close(), data, outcome, cuts, places);
        }

        /** The same with one cut, where the connection is closed after the first part: what does the program do with half a message? */
        public <O> Splits<O> eachTruncation(byte[] data, Function<? super World, ? extends O> outcome) {
            return Splits.of(server.world, (w, part) -> on(w).send(part), w -> on(w).close(), data, outcome, 0);
        }

        /** This connection in a copy of its world. */
        public Connection on(World copy) {
            return server.on(copy).connections.get(number);
        }

        private void write(byte[] data) {
            if (server.watch != null && server.watch.drops(number, lastRequest(), data)) {
                silent = true;
                if (server.watch.closes) {
                    close();
                }
            }
            if (silent) {
                return;
            }
            if (!open) {
                throw new UncheckedIOException(
                        new SocketException("cannot send " + data.length + " bytes: connection " + number + " is closed"));
            }
            log.add(new Message(false, data));
            server.process.act(ScriptedProcess.Act.write(socket, data));
        }

        private byte[] lastRequest() {
            for (int i = log.size(); i-- > 0; ) {
                if (log.get(i).received()) {
                    return log.get(i).data();
                }
            }
            return new byte[0];
        }

        private Connection on(Server server) {
            Connection copy = new Connection(server, new ScriptedProcess.OpenFile(server.process, socket.number()), number);
            copy.log.addAll(log);
            copy.held.addAll(held);
            copy.delayed.addAll(delayed);
            copy.unread.writeBytes(unread.toByteArray());
            copy.holding = holding;
            copy.exchange = exchange;
            copy.requests = requests;
            copy.open = open;
            copy.silent = silent;
            return copy;
        }

        @Override
        public String toString() {
            return "connection " + number;
        }
    }

    private final World world;
    private final int port;
    private final Machine machine;
    private final ScriptedProcess process;
    private final ScriptedProcess.OpenFile listener;
    private final ScriptedProcess.OpenFile watcher;
    private final List<Connection> connections = new ArrayList<>();
    /** During {@link #eachDroppedReply}. */
    private DroppedReplies.Watch watch;
    private Consumer<Connection> onConnect = c -> {};
    private BiConsumer<Connection, byte[]> onData = (c, data) -> {};
    private Consumer<Connection> onClose = c -> {};

    private Server(World world, int port, Machine machine, ScriptedProcess process, int listener, int watcher) {
        this.world = world;
        this.port = port;
        this.machine = machine;
        this.process = process;
        this.listener = new ScriptedProcess.OpenFile(process, listener);
        this.watcher = new ScriptedProcess.OpenFile(process, watcher);
    }

    static Server listen(World world, Machine machine, int port) {
        ScriptedProcess process = machine.scriptedProcess("server");
        ScriptedProcess.OpenFile listener = process.listen(port), watcher = process.watcher();
        process.act(ScriptedProcess.Act.watch(watcher, listener));
        Server server = new Server(world, port, machine, process, listener.number(), watcher.number());
        world.servers.put(process.id, server);
        server.waitAgain();
        return server;
    }

    /** Called with each connection that the server accepts. */
    public Server onConnect(Consumer<? super Connection> handler) {
        onConnect = handler::accept;
        return this;
    }

    /** Called with the data that arrived on a connection. TCP may divide a message or join two. */
    public Server onData(BiConsumer<? super Connection, byte[]> handler) {
        onData = handler::accept;
        return this;
    }

    /** Called when the program has closed a connection. */
    public Server onClose(Consumer<? super Connection> handler) {
        onClose = handler::accept;
        return this;
    }

    /** {@link #replay(Recording, int)} without holding any reply. */
    public Server replay(Recording recording) {
        return replay(recording, Integer.MAX_VALUE);
    }

    /**
     * Repeats on each connection what a recorded server sent. The requests are counted and not compared, because they differ
     * from run to run (process ids, names, times): what the recorded server sent after the client's n-th message is sent after
     * the n-th message again. This replaces the handlers of {@link #onConnect} and {@link #onData}.
     *
     * @param holdFrom from this exchange on, {@link Connection#hold} is on: {@link Connection#release(int)} sends single messages.
     *     {@link Recording#exchangeContaining} finds one by what the client sent
     */
    public Server replay(Recording recording, int holdFrom) {
        onConnect(c -> c.replay(recording, holdFrom));
        return onData((c, data) -> {
            for (byte[] request : recording.messages.apply(c.unread())) {
                c.consume(request.length);
                c.requests++;
            }
            c.replay(recording, holdFrom);
        });
    }

    /** The machine that the server runs on. */
    public Machine machine() {
        return machine;
    }

    /** The IP address of the machine, which the program connects to. */
    public String address() {
        return machine.address();
    }

    public int port() {
        return port;
    }

    /** The connections in the order in which they were accepted, with those that are closed. */
    public List<Connection> connections() {
        return List.copyOf(connections);
    }

    /** What went over each connection, one line for each piece. */
    public String transcript() {
        List<String> lines = new ArrayList<>();
        connections.forEach(c -> c.log.forEach(m -> lines.add(c.number + " " + m)));
        return String.join("\n", lines);
    }

    static String shown(byte[] data) {
        return '"' + Exchange.shown(data.length > 60 ? Arrays.copyOf(data, 60) : data) + '"' + (data.length > 60 ? "..." : "");
    }

    /** {@link #eachDroppedReply(Function, boolean, Predicate)} for every reply. The connection stays open. */
    public <O> DroppedReplies<O> eachDroppedReply(Function<? super World, ? extends O> outcome) {
        return eachDroppedReply(outcome, false, reply -> true);
    }

    /**
     * Shows what the program does when the server has carried out a request but its reply is lost. Runs a copy of the world with
     * every reply delivered, and then one for each reply of that run with only that reply dropped, and lists the runs whose
     * outcome differs:
     *
     * <pre>{@code
     * DroppedReplies<Long> dropped = server.eachDroppedReply(w -> {
     *     w.run().go();
     *     return payments(server.on(w));
     * });
     * assertEquals(List.of(), dropped.different(), dropped.toString());
     * }</pre>
     *
     * @param outcome runs the world that it is given and returns what a user would notice. {@link #on} is the server of that
     *     world. What it throws in a run with a dropped reply counts as an outcome
     * @param close whether the server closes the connection instead of replying. Otherwise the connection stays open and nothing
     *     more arrives on it, so that a program without a timeout waits forever
     * @param only chooses the replies to drop
     */
    public <O> DroppedReplies<O> eachDroppedReply(
            Function<? super World, ? extends O> outcome, boolean close, Predicate<? super DroppedReplies.Reply> only) {
        DroppedReplies.Watch all = new DroppedReplies.Watch(0, false);
        O baseline;
        try (World copy = world.copy()) {
            on(copy).watch = all;
            baseline = outcome.apply(copy);
        }
        List<DroppedReplies.Reply> replies = all.replies();
        List<DroppedReplies.Run<O>> runs = new ArrayList<>();
        for (DroppedReplies.Reply reply : replies) {
            if (!only.test(reply)) {
                continue;
            }
            DroppedReplies.Watch one = new DroppedReplies.Watch(reply.number(), close);
            FaultRun<O> came;
            try (World copy = world.copy()) {
                on(copy).watch = one;
                came = FaultSweeps.run(Optional.empty(), "", copy, outcome);
            }
            // Up to the dropped reply nothing differs, unless the outcome depends on more than its world.
            if (!one.isSameUpTo(reply.number(), replies)) {
                throw new IllegalArgumentException("the run that drops " + reply + " differs from the baseline before that reply: the"
                        + " outcome must depend only on the world it is given, and handlers must not keep state that copies share");
            }
            runs.add(new DroppedReplies.Run<>(reply, came.outcome(), came.error()));
        }
        return new DroppedReplies<>(baseline, replies, runs);
    }

    /** This server in a copy of its world. */
    public Server on(World copy) {
        return copy.servers.get(process.id);
    }

    /** Makes the server of a copy of the world. */
    void follow(World copy) {
        Server twin = new Server(copy, port, new Machine(copy, machine.number()), new ScriptedProcess(copy, process.id), listener.number(), watcher.number());
        twin.onConnect = onConnect;
        twin.onData = onData;
        twin.onClose = onClose;
        twin.watch = watch == null ? null : watch.copy();
        connections.forEach(c -> twin.connections.add(c.on(twin)));
        copy.servers.put(process.id, twin);
    }

    /** What is pending on each connection, as a run's diagnostics say it. */
    List<String> diagnostics() {
        return connections.stream()
                .flatMap(c -> c.pendingReply().map(o -> "the server on port " + port + " " + o + " on connection " + c.number).stream())
                .toList();
    }

    /**
     * Accepts the connections that wait, reads what has arrived, and calls the handlers. Every run does so; call it only
     * after single steps ({@link World#step}).
     */
    public void serve() {
        process.woken();
        sendDue();
        for (Optional<ScriptedProcess.OpenFile> next; (next = process.tryAct(ScriptedProcess.Act.accept(listener))).isPresent(); ) {
            process.act(ScriptedProcess.Act.watch(watcher, next.get()));
            Connection connection = new Connection(this, next.get(), connections.size());
            connections.add(connection);
            onConnect.accept(connection);
        }
        for (Connection c : connections()) {
            while (c.open) {
                Optional<byte[]> data;
                try {
                    data = process.tryAct(ScriptedProcess.Act.read(c.socket, 1 << 20));
                } catch (KernelException reset) {
                    break;
                }
                if (data.isEmpty()) {
                    break;
                }
                if (data.get().length == 0) {
                    c.close();
                    onClose.accept(c);
                    break;
                }
                c.log.add(new Message(true, data.get()));
                c.unread.writeBytes(data.get());
                onData.accept(c, data.get());
            }
        }
        waitAgain();
    }

    /** Sends the delayed replies whose time has come, the earliest first. */
    private void sendDue() {
        record Due(Connection to, Delayed reply) {}
        long now = now();
        List<Due> due = connections.stream()
                .flatMap(c -> c.delayed.stream().filter(d -> d.at <= now).map(d -> new Due(c, d)))
                .sorted(Comparator.comparingLong(d -> d.reply.at))
                .toList();
        due.stream().filter(d -> d.to.open).forEach(d -> d.to.send(d.reply.data));
        connections.forEach(c -> c.delayed.removeIf(d -> d.at <= now));
    }

    /** Waits for the program, and at most until the next delayed reply is due. */
    private void waitAgain() {
        connections.stream()
                .filter(c -> c.open)
                .flatMap(c -> c.delayed.stream())
                .mapToLong(Delayed::at)
                .min()
                .ifPresentOrElse(
                        at -> process.waitOn(watcher, Duration.ofNanos(Math.max(at - now(), 0))),
                        () -> process.waitOn(watcher));
    }

    private long now() {
        return machine.clock().monotonic().toNanos();
    }

    /** A reply on its way out, with its time on the server's monotonic clock. */
    private record Delayed(long at, byte[] data) {}

    @Override
    public String toString() {
        return "server on port " + port + " of " + machine;
    }
}
