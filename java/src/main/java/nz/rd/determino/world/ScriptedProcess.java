package nz.rd.determino.world;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * A scripted process with no program: the test specifies what it does, one kernel call at a time
 * ({@link Machine#scriptedProcess}). Files, locks and the network treat it as any other process; only what it does next is
 * controlled by the test.
 *
 * <p>If the kernel refuses a call, it throws {@link KernelException}, and the process continues. If a call would have
 * to wait, it throws {@link NotReachedException}, and nothing has happened. After {@link #leave}, the process is left
 * before the call instead, and performs it when it can while the world goes on.
 */
public final class ScriptedProcess extends EmulatedProcess {
    ScriptedProcess(World world, String id) {
        super(world, id);
    }

    /** An action the process can be told to perform, and its result. */
    public static final class Act<T> {
        /** How an answer in words is read. */
        interface Reader<T> {
            T of(ScriptedProcess p, List<String> words);
        }

        private final Reader<T> reader;
        private final List<Object> words;

        private Act(Reader<T> reader, Object... words) {
            this.reader = reader;
            this.words = List.of(words);
        }

        private static final Reader<Void> NOTHING = (p, words) -> null;
        private static final Reader<OpenFile> OPEN = (p, words) -> new OpenFile(p, Integer.parseInt(words.get(0)));
        private static final Reader<Long> NUMBER = (p, words) -> Long.valueOf(words.get(0));

        /**
         * The {@code how} argument is {@code r}, {@code w}, {@code a} or {@code x}, and optionally {@code +}, as in C's
         * {@code fopen}.
         */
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

        /** Anything already at the new name is replaced. */
        public static Act<Void> rename(String path, String to) {
            return new Act<>(NOTHING, "rename", path, to);
        }

        /** The names of a file's extended attributes, such as {@code user.note}. */
        public static Act<List<String>> attributes(String path) {
            return new Act<>((p, words) -> words, "attributes", path);
        }

        public static Act<byte[]> getAttribute(String path, String name) {
            return new Act<>((p, words) -> words.get(0).getBytes(StandardCharsets.ISO_8859_1), "get attribute", path, name);
        }

        /**
         * Sets an extended attribute of a file ({@code setxattr}). On Linux the name begins with {@code user.}; those that begin
         * with {@code trusted.} or {@code security.} are for root.
         */
        public static Act<Void> setAttribute(String path, String name, byte[] value) {
            return new Act<>(NOTHING, "set attribute", path, name, new String(value, StandardCharsets.ISO_8859_1));
        }

        public static Act<Void> removeAttribute(String path, String name) {
            return new Act<>(NOTHING, "remove attribute", path, name);
        }

        /** Creates a file without a name, as Linux's {@code memfd_create} does, open for reading and writing. */
        public static Act<OpenFile> memoryFile() {
            return new Act<>(OPEN, "memory file");
        }

        /**
         * Sets the permission bits that new files and directories of the process will lack. Returns the previous ones, which
         * are octal 022 at first.
         */
        public static Act<Long> umask(int mask) {
            return new Act<>(NUMBER, "umask", mask);
        }

        public static Act<Void> exit(int status) {
            return new Act<>(NOTHING, "exit", status);
        }

        /** Reads at most {@code count} bytes from the current file position. None at the end. */
        public static Act<byte[]> read(OpenFile file, int count) {
            return new Act<>((p, words) -> words.get(0).getBytes(StandardCharsets.ISO_8859_1), "read", file.number(), count, "");
        }

        /**
         * Receives at most {@code count} bytes that have arrived on a connection. None once the other end has closed it.
         *
         * @param peek the bytes stay there for the next call ({@code MSG_PEEK})
         * @param wait if false, the kernel refuses with {@code EAGAIN} if nothing has arrived ({@code MSG_DONTWAIT})
         */
        public static Act<byte[]> receive(OpenFile connection, int count, boolean peek, boolean wait) {
            return new Act<>((p, words) -> words.get(0).getBytes(StandardCharsets.ISO_8859_1), "receive from",
                    connection.number(), count, peek, !wait);
        }

        /** Writes at the current file position. Returns how many bytes were written. */
        public static Act<Long> write(OpenFile file, byte[] bytes) {
            return new Act<>(NUMBER, "write", file.number(), new String(bytes, StandardCharsets.ISO_8859_1), "");
        }

        /** Locks {@code count} bytes starting at {@code from}, as Java's FileLock does. */
        public static Act<Boolean> lock(OpenFile file, long from, long count, boolean shared) {
            return new Act<>(Act::truth, "lock", file.number(), from, count, shared, true);
        }

        /** Same as lock if nobody else holds the bytes; otherwise returns false. */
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

        /** Waits until the file is safe on disk: {@code fsync}. */
        public static Act<Void> sync(OpenFile file) {
            return new Act<>(NOTHING, "sync", file.number(), false);
        }

        /** Accepts the next connection made to a port it listens on. */
        public static Act<OpenFile> accept(OpenFile listener) {
            return new Act<>(OPEN, "accept", listener.number());
        }

        /** Shuts down output; what the other end sends can still be read. */
        public static Act<Void> shutdownOutput(OpenFile connection) {
            return new Act<>(NOTHING, "says all", connection.number());
        }

        public static Act<Void> close(OpenFile file) {
            return new Act<>(NOTHING, "close", file.number());
        }

        /**
         * The watcher ({@link ScriptedProcess#watcher}) tells from now on when this file has something to read: a connection to
         * accept on a listener, bytes on a connection, or the other end's close.
         */
        public static Act<Void> watch(OpenFile watcher, OpenFile file) {
            return new Act<>(NOTHING, "watch", watcher.number(), file.number());
        }

        /** The watcher no longer watches this file. */
        public static Act<Void> unwatch(OpenFile watcher, OpenFile file) {
            return new Act<>(NOTHING, "unwatch", watcher.number(), file.number());
        }

        private static Boolean truth(ScriptedProcess p, List<String> words) {
            return words.get(0).equals("true");
        }

        @Override
        public String toString() {
            return words.toString();
        }
    }

    /** The number of a file or a connection that the process has open. */
    public record OpenFile(ScriptedProcess process, int number) {}

    /** Performs this act now. */
    public <T> T act(Act<T> act) {
        List<String> result = world.ask("act", all(act));
        if (result.isEmpty()) {
            throw new NotReachedException(this + " would have to wait for " + act + "; after `leave` it can wait");
        }
        return read(act, result);
    }

    /** The same for an act with a result. Empty if it would have to wait; then nothing has happened. */
    public <T> Optional<T> tryAct(Act<T> act) {
        List<String> result = world.ask("act", all(act));
        return result.isEmpty() ? Optional.empty() : Optional.of(read(act, result));
    }

    /** Opens a watcher, which tells which of its files have something to read. {@link Act#watch} adds a file. */
    public OpenFile watcher() {
        return act(new Act<>(Act.OPEN, "watcher"));
    }

    /**
     * Between its acts, the process waits from now on for what this watcher has to tell. When a file that the watcher watches
     * has something, the process wakes as a step of its own in a run, before any time goes by, and the run calls what
     * {@link World#attach} gave for the process.
     */
    public void waitOn(OpenFile watcher) {
        world.ask("waits on", id, watcher.number());
    }

    /**
     * The same, and the process wakes at the latest when this much time has gone by on its machine's monotonic clock, with no files
     * in {@link #woken}. This ends one wait: later ones have no limit until this is called again.
     */
    public void waitOn(OpenFile watcher, Duration time) {
        world.ask("waits on", id, watcher.number(), time.toNanos());
    }

    /** Between its acts, the process no longer waits for a watcher. */
    public void stopWaiting() {
        world.ask("waits on", id);
    }

    /** The files that woke the process from its wait, once: the process then waits again. Empty if nothing woke it. */
    public List<OpenFile> woken() {
        return world.ask("woken", id).stream().skip(1).map(n -> new OpenFile(this, Integer.parseInt(n))).toList();
    }

    /** Leaves the process before this act; it performs it when it can while the world goes on. */
    public void leave(Act<?> act) {
        world.ask("leave", all(act));
    }

    /** Returns the result of an act that the process was left before. */
    public <T> T answer(Act<T> act) {
        List<String> result = world.ask("answer", id);
        if (result.isEmpty()) {
            throw new NotReachedException(this + " has no answer yet: next step is " + main().nextStep());
        }
        return read(act, result);
    }

    /**
     * Requests a connection to whoever listens at {@code port} on the target machine, and leaves the process before
     * that act: the request has to arrive there. The returned act is for {@link #answer}.
     */
    public Act<OpenFile> connect(Machine to, int port) {
        return connect(world.ask("address", to.number()).get(0), port);
    }

    Act<OpenFile> connect(String address, int port) {
        OpenFile socket = act(new Act<>(Act.OPEN, "socket"));
        Act<OpenFile> connect = new Act<>(Act.OPEN, "connect", socket.number(), address, port);
        leave(connect);
        return connect;
    }

    /** Starts listening for connections on {@code port}; {@link Act#accept} returns them. */
    public OpenFile listen(int port) {
        OpenFile socket = act(new Act<>(Act.OPEN, "socket"));
        act(new Act<>(Act.NOTHING, "bind", socket.number(), port));
        act(new Act<>(Act.NOTHING, "listen", socket.number()));
        return socket;
    }

    private Object[] all(Act<?> act) {
        return Stream.concat(Stream.of(id), act.words.stream()).toArray();
    }

    private <T> T read(Act<T> act, List<String> result) {
        if (result.get(0).equals("error")) {
            throw new KernelException(result.get(1), act.toString());
        }
        return act.reader.of(this, new ArrayList<>(result.subList(1, result.size())));
    }
}
