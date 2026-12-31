package nz.rd.determino.world;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * A connection to a server in the world, with the test as the client ({@link World#connectClient(int)}).
 *
 * <pre>{@code
 * Client client = world.connectClient(7000);
 * client.request();                      // what the server sends by itself, such as a greeting
 * byte[] reply = client.request("PIN 1234\n");
 * }</pre>
 */
public final class Client {
    /** How the server ended the connection, as far as the client has read. */
    public enum End { CLOSED, RESET }

    /** What is more than the buffers hold is sent in pieces of so many bytes. */
    private static final int PIECE = 16_384;

    private static final long MOST = 1_000_000_000;

    private final World world;
    private final ScriptedProcess.OpenFile socket;
    private End ended;

    private Client(World world, ScriptedProcess.OpenFile socket, End ended) {
        this.world = world;
        this.socket = socket;
        this.ended = ended;
    }

    static Client connect(World world, Machine server, int port) {
        ScriptedProcess process = server.scriptedProcess("client");
        ScriptedProcess.Act<ScriptedProcess.OpenFile> connect = process.connect("127.0.0.1", port);
        world.run().holdTime().maxSteps(MOST).go();
        try {
            return new Client(world, process.answer(connect), null);
        } catch (KernelException e) {
            if (!e.error().endsWith("ECONNREFUSED")) {
                throw e;
            }
            throw new KernelException(e.error(), "connect: " + whoListens(world, server, port));
        }
    }

    /** Why nobody took the connection: the ports that are open, and a program that has ended, with the last line it printed. */
    private static String whoListens(World world, Machine server, int port) {
        List<Integer> open = world.sockets().stream()
                .filter(s -> s.machine() == server.number() && s.state().equals("listening"))
                .map(s -> Integer.valueOf(s.local().substring(s.local().lastIndexOf(':') + 1))).distinct().sorted().toList();
        if (open.contains(port)) {
            return "the server opened port " + port + " only after this; run the world until it listens, and then connect";
        }
        String ports = open.isEmpty() ? "none" : open.stream().map(String::valueOf).collect(Collectors.joining(", "));
        String why = "nothing listens on port " + port + " of this machine; open: " + ports;
        OptionalInt status = OptionalInt.empty();
        for (EmulatedProcess p : server.processes()) {
            status = p.status().isPresent() ? p.status() : status;
        }
        if (status.isPresent()) {
            String[] lines = server.console().strip().split("\\R");
            String last = lines[lines.length - 1];
            why += "; a program has ended with status " + status.getAsInt()
                    + (last.isEmpty() ? "" : "; the console's last line: " + last);
        }
        return why;
    }

    /** The world of the server. */
    public World world() {
        return world;
    }

    /** The connection itself, for what {@link #request(byte[])} doesn't do, such as {@link ScriptedProcess.Act#shutdownOutput}. */
    public ScriptedProcess.OpenFile socket() {
        return socket;
    }

    /** How the server ended the connection, as far as the client has read. Empty if it is still open. */
    public Optional<End> ended() {
        return Optional.ofNullable(ended);
    }

    /** Sends nothing, and returns what the server sends by itself, such as a greeting. */
    public byte[] request() {
        return request(new byte[0]);
    }

    /** The same with a text as UTF-8. */
    public byte[] request(String data) {
        return request(data.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Sends the data, runs the world until nothing more can happen, and returns all bytes that have arrived. Time stands still
     * meanwhile, so that no timeout of the server expires while the test waits for the reply.
     *
     * @throws NotReachedException if the server is still busy after a billion steps, or doesn't read the data
     */
    public byte[] request(byte[] data) {
        return request(data, Duration.ZERO, MOST);
    }

    /**
     * The same, and then lets time advance by at most this much, for a server that replies after a delay, or to see a timeout.
     *
     * @param maxSteps the limit for each run of the world
     */
    public byte[] request(byte[] data, Duration time, long maxSteps) {
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        int sent = 0;
        while (true) {
            int now = write(data, sent);
            sent += now;
            ran(world.run().holdTime().maxSteps(maxSteps).go());
            byte[] part = read();
            all.writeBytes(part);
            if (ended != null || sent == data.length && part.length == 0) {
                break;
            }
            if (now == 0 && part.length == 0) {
                throw new NotReachedException("the server does not read: " + (data.length - sent) + " bytes could not be sent");
            }
        }
        if (!time.isZero() && ended == null) {
            ran(world.run().maxSteps(maxSteps).advanceTime(time));
            byte[] part = read();
            all.writeBytes(part);
            if (part.length > 0 && ended == null) {
                all.writeBytes(request(new byte[0], Duration.ZERO, maxSteps));
            }
        }
        return all.toByteArray();
    }

    /** This connection in a copy of its world ({@link World#copy}), to try several requests from the same moment. */
    public Client on(World copy) {
        ScriptedProcess process = new ScriptedProcess(copy, socket.process().id);
        return new Client(copy, new ScriptedProcess.OpenFile(process, socket.number()), ended);
    }

    /**
     * Shows whether the program depends on how data is divided into TCP segments. Runs {@code outcome} with the data sent in one
     * piece, then once for each place to cut it, where the program reads the first part before the rest is sent, and once with
     * every byte by itself. Each run starts from a copy of the world as it is now, and the world itself does not move.
     *
     * <pre>{@code
     * Splits<String> splits = client.eachSplit("GET\r\n".getBytes(), w -> new String(client.on(w).request()));
     * assertEquals(List.of(), splits.different(), splits.toString());
     * }</pre>
     *
     * @param outcome runs the world that it is given and returns what a user would notice. {@link #on} is this connection in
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
        return Splits.of(world, (w, part) -> on(w).sendPart(part), w -> on(w).close(), data, outcome, cuts, places);
    }

    /** The same with one cut, where the connection is closed after the first part: what does the program do with half a message? */
    public <O> Splits<O> eachTruncation(byte[] data, Function<? super World, ? extends O> outcome) {
        return Splits.of(world, (w, part) -> on(w).sendPart(part), w -> on(w).close(), data, outcome, 0);
    }

    private void sendPart(byte[] part) {
        socket.process().act(ScriptedProcess.Act.write(socket, part));
    }

    private void close() {
        socket.process().act(ScriptedProcess.Act.close(socket));
    }

    /**
     * Sends each of the messages from this moment, each in its own copy of the world, and lists the replies. With a greater depth,
     * each message is sent again after each of these, and so on: all sequences of up to {@code depth} messages. What does the
     * server allow before a login, or after half of one?
     *
     * <pre>{@code
     * Exchanges tree = client.eachExchange(List.of("PIN 1234\n", "PIN 0\n", "OPEN\n"), 2);
     * System.out.println(tree);
     * }</pre>
     *
     * <p>The server isn't started again and no message is sent twice, so a thousand exchanges with a small server take seconds. A
     * sequence stops where the server ends the connection. This client stays where it is.
     *
     * @param messages texts, which are also their names
     * @throws IllegalArgumentException if there are more than 1000 exchanges: 10 messages with a depth of 3 are 1110
     */
    public Exchanges eachExchange(Collection<String> messages, int depth) {
        Map<String, byte[]> named = new LinkedHashMap<>();
        messages.forEach(m -> named.put(Exchange.shown(m.getBytes(StandardCharsets.UTF_8)), m.getBytes(StandardCharsets.UTF_8)));
        return eachExchange(last -> named, depth, 1000, MOST);
    }

    /**
     * The same with messages that can repeat something from the reply, such as a token.
     *
     * @param messages is given the last exchange, empty at first, and returns what to send next, by name
     * @param most the limit for the number of exchanges
     * @param maxSteps as for {@link #request(byte[], Duration, long)}, for each message
     */
    public Exchanges eachExchange(Function<Optional<Exchange>, Map<String, byte[]>> messages, int depth, int most, long maxSteps) {
        if (depth < 1) {
            throw new IllegalArgumentException("depth must be at least 1");
        }
        return Exchanges.of(this, messages, depth, most, maxSteps);
    }

    /** How many bytes the connection took: all in one piece, or, if that doesn't fit, as many pieces as do. */
    private int write(byte[] data, int from) {
        int at = from;
        for (int size : new int[] {data.length - from, PIECE}) {
            try {
                while (at < data.length) {
                    byte[] piece = Arrays.copyOfRange(data, at, Math.min(data.length, at + size));
                    at += Math.toIntExact(socket.process().act(ScriptedProcess.Act.write(socket, piece)));
                }
            } catch (NotReachedException full) {
                // Smaller pieces may fit, or the rest goes after the server has read.
            }
        }
        return at - from;
    }

    /** What has arrived, without waiting. */
    private byte[] read() {
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        while (ended == null) {
            try {
                byte[] part = socket.process().act(ScriptedProcess.Act.read(socket, 1 << 20));
                all.writeBytes(part);
                ended = part.length == 0 ? End.CLOSED : null;
            } catch (NotReachedException nothing) {
                break;
            } catch (KernelException e) {
                if (!e.error().endsWith("ECONNRESET")) {
                    throw e;
                }
                ended = End.RESET;
            }
        }
        return all.toByteArray();
    }

    private static void ran(Ended ended) {
        if (ended.reason() == Ended.Reason.LIMIT) {
            throw new NotReachedException("the server is still busy: " + ended);
        }
    }

    @Override
    public String toString() {
        return "client " + socket.process() + ended().map(e -> ", " + e.name().toLowerCase(java.util.Locale.ROOT)).orElse("");
    }
}
