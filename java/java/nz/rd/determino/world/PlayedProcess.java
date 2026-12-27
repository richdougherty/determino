package nz.rd.determino.world;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * A process without a program: the test says what it does, one call of the kernel's at a time ({@link Machine#process}). Files, locks
 * and the network treat it as any other process; only what it does next is the test's to say.
 *
 * <p>What the kernel refuses is a {@link KernelException}, and the process goes on. If a call would have to wait, it is a
 * {@link NotReachedException}, and nothing has happened. After {@link #leave} the process stands before the call instead, and does it
 * when it can while the world goes on.
 */
public final class PlayedProcess extends EmulatedProcess {
    PlayedProcess(World world, String of) {
        super(world, of);
    }

    /** What the process can be told to do, and what comes of it. */
    public static final class Act<T> {
        /** How an answer in words is read. */
        interface Reads<T> {
            T of(PlayedProcess p, List<String> words);
        }

        private final Reads<T> reads;
        private final List<Object> words;

        private Act(Reads<T> reads, Object... words) {
            this.reads = reads;
            this.words = List.of(words);
        }

        private static final Reads<Void> NOTHING = (p, words) -> null;
        private static final Reads<OpenFile> OPEN = (p, words) -> new OpenFile(p, Integer.parseInt(words.get(0)));
        private static final Reads<Long> NUMBER = (p, words) -> Long.valueOf(words.get(0));

        /** How is {@code r}, {@code w}, {@code a} or {@code x}, and maybe a {@code +}, as C's {@code fopen} has them. */
        public static Act<OpenFile> open(String path, String how) {
            return new Act<>(OPEN, "open", path, how);
        }

        public static Act<List<String>> list(String path) {
            return new Act<>((p, words) -> words, "list", path);
        }

        public static Act<Void> makeDirectory(String path) {
            return new Act<>(NOTHING, "make directory", path);
        }

        public static Act<Void> remove(String path) {
            return new Act<>(NOTHING, "remove", path);
        }

        public static Act<Void> removeDirectory(String path) {
            return new Act<>(NOTHING, "remove directory", path);
        }

        /** What was there by the new name is replaced. */
        public static Act<Void> rename(String path, String to) {
            return new Act<>(NOTHING, "rename", path, to);
        }

        public static Act<Void> exit(int status) {
            return new Act<>(NOTHING, "exit", status);
        }

        /** So many bytes at most, from where the file is. None at the end. */
        public static Act<byte[]> read(OpenFile file, int count) {
            return new Act<>((p, words) -> words.get(0).getBytes(StandardCharsets.ISO_8859_1), "read", file.number(), count, "");
        }

        /** Where the file is. Gives how many bytes it wrote. */
        public static Act<Long> write(OpenFile file, byte[] bytes) {
            return new Act<>(NUMBER, "write", file.number(), new String(bytes, StandardCharsets.ISO_8859_1), "");
        }

        /** So many bytes from there on are locked, as Java's FileLock does it. */
        public static Act<Boolean> lock(OpenFile file, long from, long count, boolean shared) {
            return new Act<>(Act::truth, "lock", file.number(), from, count, shared, true);
        }

        /** The same if nobody else has them; else it is false. */
        public static Act<Boolean> tryLock(OpenFile file, long from, long count, boolean shared) {
            return new Act<>(Act::truth, "lock", file.number(), from, count, shared, false);
        }

        public static Act<Void> unlock(OpenFile file, long from, long count) {
            return new Act<>(NOTHING, "unlock", file.number(), from, count);
        }

        public static Act<Void> seek(OpenFile file, long to) {
            return new Act<>(NOTHING, "seek", file.number(), to);
        }

        public static Act<Long> size(OpenFile file) {
            return new Act<>(NUMBER, "size", file.number());
        }

        public static Act<Void> truncate(OpenFile file, long size) {
            return new Act<>(NOTHING, "resize", file.number(), size);
        }

        /** Until it is safe on the disk: {@code fsync}. */
        public static Act<Void> sync(OpenFile file) {
            return new Act<>(NOTHING, "sync", file.number(), false);
        }

        /** The next connection that somebody has made with a port that it listens at. */
        public static Act<OpenFile> accept(OpenFile listener) {
            return new Act<>(OPEN, "accept", listener.number());
        }

        /** Nothing more comes from here; what the other end sends can still be read. */
        public static Act<Void> shutOutput(OpenFile connection) {
            return new Act<>(NOTHING, "says all", connection.number());
        }

        public static Act<Void> close(OpenFile file) {
            return new Act<>(NOTHING, "close", file.number());
        }

        private static Boolean truth(PlayedProcess p, List<String> words) {
            return words.get(0).equals("true");
        }

        @Override
        public String toString() {
            return words.toString();
        }
    }

    /** The number of a file or a connection that the process has open. */
    public record OpenFile(PlayedProcess process, int number) {}

    /** It does this now. */
    public <T> T act(Act<T> act) {
        List<String> came = world.ask("act", all(act));
        if (came.isEmpty()) {
            throw new NotReachedException(this + " would have to wait for " + act + "; after `leave` it does");
        }
        return read(act, came);
    }

    /** It stands before this from now on, and does it when it can while the world goes on. */
    public void leave(Act<?> act) {
        world.ask("leave", all(act));
    }

    /** What came of an act that it was left before. */
    public <T> T answer(Act<T> act) {
        List<String> came = world.ask("answer", of);
        if (came.isEmpty()) {
            throw new NotReachedException(this + " has no answer yet: it stands before " + main().stands());
        }
        return read(act, came);
    }

    /**
     * Asks for a connection with who listens at this port of a machine, and is left before that: its request has to arrive there. What
     * is given is for {@link #answer}.
     */
    public Act<OpenFile> connects(Machine to, int port) {
        OpenFile socket = act(new Act<>(Act.OPEN, "socket"));
        Act<OpenFile> connect = new Act<>(Act.OPEN, "connect", socket.number(), world.ask("address", to.number()).get(0), port);
        leave(connect);
        return connect;
    }

    /** Connections to this port are let in; {@link Act#accept} gives them. */
    public OpenFile listen(int port) {
        OpenFile socket = act(new Act<>(Act.OPEN, "socket"));
        act(new Act<>(Act.NOTHING, "bind", socket.number(), port));
        act(new Act<>(Act.NOTHING, "listen", socket.number()));
        return socket;
    }

    private Object[] all(Act<?> act) {
        return Stream.concat(Stream.of(of), act.words.stream()).toArray();
    }

    private <T> T read(Act<T> act, List<String> came) {
        if (came.get(0).equals("error")) {
            throw new KernelException(came.get(1), act.toString());
        }
        return act.reads.of(this, new ArrayList<>(came.subList(1, came.size())));
    }
}
