package nz.rd.determino.internal.sandbox;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.NoSuchFileException;
import java.nio.file.OpenOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Op;

/**
 * Each host's disk, engine-side: files and directories that its nodes share and that outlive them. A file has what
 * it holds now and what it holds durably: a sync makes them the same; a process killed loses nothing (the operating
 * system has it); a host that loses power keeps, of each file not synced, what it had durably or what it held, as
 * the oracle decides. Nothing here ever reaches the host JVM's file system.
 *
 * <p>Ops: what a file holds is its own target; whether anything exists (creating, deleting, renaming, listing,
 * asking) is the whole disk's, so a listing and a creation conflict.
 */
public final class Disks {
    private final Machine machine;

    Disks(Machine machine) {
        this.machine = machine;
    }

    /** The owner, in {@link FileState#execute}; and its group and the rest. */
    static final int OWNER = 1, OTHERS = 2;

    static final class FileState {
        /**
         * The paths it has had, the one it was made at first. What a step does to a file it says of each of them ({@link
         * #touching}): a stream opened before a rename and one opened after it are at one file under two names.
         */
        final List<String> names = new ArrayList<>();

        FileState(String path) {
            names.add(path);
        }

        /** The process that holds the lock on it; one that has died holds nothing. */
        Nodes.Node lockHolder;

        /** Null: not there now. */
        byte[] current;
        /** Null: not there after a power cut. */
        byte[] durable;
        /**
         * The host in whose journal its name still is, not yet surely on the disk; null once it is. After a power cut a
         * file never synced may be missing only while this is set.
         */
        String nameIn;
        /** When its contents last changed, in virtual milliseconds. */
        long written;
        /** What it gives as its time, by the run's wall clock: when its contents last changed, or as the program set it. */
        long modified = TimeRt.EPOCH_MILLIS;

        void changed(long nowMillis) {
            written = nowMillis;
            modified = TimeRt.EPOCH_MILLIS + nowMillis;
        }

        boolean readOnly;
        /** Who may run it: {@link #OWNER}, {@link #OTHERS}, both or, as a file is made, neither. */
        int execute;
        /**
         * The class path's file it is as yet, unchanged ({@link ClassPath.Tree}): its contents, {@link #UNREAD} here, are
         * read when first asked for. Else null.
         */
        ClassPath.Entry from;

        static final byte[] UNREAD = {};

        /** Reads its contents, if they are still the class path's. */
        void read() {
            if (from != null) {
                durable = from.contents();
                current = durable.clone();
                from = null;
            }
        }

        long length() {
            return from != null ? from.length() : current.length;
        }
        /** Its mappings: they belong to the file, not its name, so a rename takes them along. */
        List<Mapping> mappings;
    }

    // ---- memory-mapped files: the page cache, shared between a file and its mappings ----

    /**
     * A {@code FileChannel.map} of {@code buffer.capacity()} bytes at {@code position}. The guest's view is a direct
     * buffer of the host's (the JDK's own {@code MappedByteBuffer} type), so its reads and writes are plain memory,
     * not steps. What it holds and what the file holds are made one at each of the file's steps ({@link #share}):
     * the changes a mapping made since then go into the file, and the file's into every mapping.
     */
    static final class Mapping {
        final Nodes.Node node;
        final long position;
        final java.nio.ByteBuffer buffer;
        /** What {@link #buffer} held when it was last made one with the file. */
        final byte[] seen;
        /** {@code READ_WRITE}: its writes reach the file. Otherwise it only sees the file's. */
        final boolean shared;
        /** {@code PRIVATE}: a copy, sees nothing more once mapped. */
        final boolean copy;

        final long address;

        Mapping(
                Nodes.Node node,
                long position,
                java.nio.ByteBuffer buffer,
                boolean shared,
                boolean copy,
                long address) {
            this.node = node;
            this.position = position;
            this.buffer = buffer;
            this.seen = new byte[buffer.capacity()];
            this.shared = shared;
            this.copy = copy;
            this.address = address;
        }
    }

    /** What a change to each thing on a disk (a name, a file's contents, a directory's entries) is shown and seen through. */
    private final Map<Object, Object> changes = new HashMap<>();

    /**
     * A step on the disk that finds {@code paths} by name, or none. Under a processor's model, what a thread did before
     * it changed something here is seen by a thread that then sees the change ({@link Machine#systemCallsOrder}). A file that
     * wasn't there yet, or another file, hands nothing over; but each call is a full barrier for its own thread.
     */
    private void step(Ctx ctx, Op op, String... paths) {
        boolean orders = machine.systemCallsOrder(ctx);
        if (orders) {
            machine.drain(ctx); // Before a change can be seen; and no store waits longer than a native method's barrier.
        }
        machine.step(ctx, orders ? machine.nativeCall(op) : op);
        if (!orders) {
            return;
        }
        machine.systemCall(ctx);
        String whole = whole(ctx);
        boolean names = false;
        for (Op.Touch t : op.touches()) {
            if (t.target().equals(whole)) {
                names = t.changes(); // The whole disk, for the search; which name it was is in paths.
            } else {
                change(ctx, t.target(), t.changes());
            }
        }
        for (String path : paths) {
            change(ctx, new Entries(whole, names ? parent(path) : path), names);
            change(ctx, new Name(whole, path), names);
            for (String at = path; !at.equals("/"); ) {
                at = parent(at);
                change(ctx, new Name(whole, at), false); // Found through its directories.
            }
        }
    }

    private void change(Ctx ctx, Object thing, boolean changes) {
        Object through = this.changes.computeIfAbsent(thing, k -> new Object());
        machine.seeing(ctx, through);
        if (changes) {
            machine.showing(ctx, through);
        }
    }

    /** Whether something is at a path, and what. */
    private record Name(String disk, String path) {}

    /** Which names a directory has in it. */
    private record Entries(String disk, String directory) {}

    /** Makes a file and its mappings one: each mapping's changes into the file, then the file into each mapping. */
    private void share(FileState f) {
        if (f != null) {
            f.read();
        }
        if (f == null || f.mappings == null || f.mappings.isEmpty() || f.current == null) {
            return;
        }
        boolean changed = false;
        for (Mapping m : f.mappings) {
            if (!m.shared) {
                continue;
            }
            int n = (int) Math.max(0, Math.min(m.seen.length, f.current.length - m.position)); // Past the end: nothing.
            for (int i = 0; i < n; i++) {
                byte b = m.buffer.get(i);
                if (b != m.seen[i]) {
                    f.current[(int) m.position + i] = b;
                    changed = true;
                }
            }
        }
        if (changed) {
            f.changed(nowMillis());
        }
        for (Mapping m : f.mappings) {
            if (m.copy) {
                continue;
            }
            int n = (int) Math.max(0, Math.min(m.seen.length, f.current.length - m.position));
            if (n > 0) {
                m.buffer.put(0, f.current, (int) m.position, n);
                System.arraycopy(f.current, (int) m.position, m.seen, 0, n);
            }
        }
    }

    private FileState shared(Disk d, String path) {
        FileState f = d.files.get(path);
        share(f);
        return f;
    }

    private static final java.lang.invoke.VarHandle ADDRESS = addressHandle();

    private static java.lang.invoke.VarHandle addressHandle() {
        try {
            return Rt.trusted().findVarHandle(java.nio.Buffer.class, "address", long.class);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    private static long address(java.nio.Buffer b) {
        return ADDRESS == null || !b.isDirect() ? 0 : (long) ADDRESS.get(b);
    }

    /**
     * {@code FileChannel.map}. {@code READ_WRITE} grows the file to cover the mapping; its writes reach the file at
     * the file's next step and are durable once forced. {@code READ_ONLY} sees the file's; {@code PRIVATE} is a copy.
     */
    java.nio.MappedByteBuffer map(Ctx ctx, OpenFile open, String mode, long position, long size) throws IOException {
        if (position < 0 || size < 0 || size > Integer.MAX_VALUE || position + size > Integer.MAX_VALUE - 8) {
            throw new IllegalArgumentException(
                    position < 0
                            ? "Negative position"
                            : size < 0 ? "Negative size" : "mapping " + size + " bytes at " + position);
        }
        step(ctx, writing(ctx, "map", open).using(name(ctx, open)));
        open.check();
        FileState f = file(open);
        boolean shared = mode.equals("READ_WRITE");
        if (shared && position + size > f.current.length) {
            f.current = Arrays.copyOf(f.current, (int) (position + size));
            f.changed(nowMillis());
            share(f);
        }
        java.nio.ByteBuffer buffer = java.nio.ByteBuffer.allocateDirect((int) size);
        machine.unsafe.offHeap.allocated(Handles.address(buffer), size);
        int n = (int) Math.max(0, Math.min(size, f.current.length - position));
        if (n > 0) {
            buffer.put(0, f.current, (int) position, n);
        }
        Mapping m = new Mapping(
                machine.world.nodes.node(ctx), position, buffer, shared, mode.equals("PRIVATE"), address(buffer));
        System.arraycopy(f.current, (int) Math.min(position, f.current.length), m.seen, 0, n);
        if (f.mappings == null) {
            f.mappings = new ArrayList<>();
        }
        f.mappings.add(m);
        java.nio.ByteBuffer view = mode.equals("READ_ONLY") ? buffer.asReadOnlyBuffer() : buffer.duplicate();
        return (java.nio.MappedByteBuffer) view;
    }

    /**
     * {@code MappedByteBuffer.force}: {@code msync}, the mapping's writes are in its file, durably. Any view of the
     * mapping will do (a duplicate, a slice); a buffer that maps nothing is left as it is.
     */
    void force(Ctx ctx, java.nio.Buffer view) {
        long a = address(view);
        if (a == 0) {
            return;
        }
        for (Disk d : byHost.values()) {
            for (Map.Entry<String, FileState> e : d.files.entrySet()) {
                List<Mapping> ms = e.getValue().mappings;
                if (ms == null) {
                    continue;
                }
                for (Mapping m : ms) {
                    if (a >= m.address && a < m.address + Math.max(1, m.seen.length)) {
                        FileState f = e.getValue();
                        String path = e.getKey();
                        step(
                                ctx,
                                touching(
                                                ctx,
                                                Op.change("force", "disk of " + m.node.diskHost + ":" + path),
                                                f,
                                                path,
                                                true)
                                        .using(new Op.Unsaid("what is durable on " + m.node.diskHost)));
                        share(f);
                        if (f.current != null) {
                            f.durable = f.current.clone();
                        }
                        return;
                    }
                }
            }
        }
    }

    /** A process ends: what its mappings wrote is in the page cache, and so the file's; the mappings go. */
    void died(Nodes.Node n) {
        for (Disk d : byHost.values()) {
            for (FileState f : d.files.values()) {
                if (f.mappings != null && f.mappings.stream().anyMatch(m -> m.node == n)) {
                    share(f);
                    f.mappings.removeIf(m -> m.node == n);
                }
            }
        }
    }

    private long nowMillis() {
        return machine.engine().now() / 1_000_000;
    }

    private static final class Disk {
        /** The devices a program under test names: {@code /dev/null} (reads: the end; writes: dropped) and {@code /dev/zero}. */
        static final String NULL = "/dev/null";

        static final String ZERO = "/dev/zero";

        final TreeMap<String, FileState> files = new TreeMap<>();
        /** The paths asked about, so already here if the class path has them ({@link Disks#mount}). */
        final java.util.Set<String> mounted = new java.util.HashSet<>();
        /** Directories that are here only as the way to the class path's: they aren't listed in their own parents. */
        final java.util.Set<String> ways = new java.util.HashSet<>();
        /**
         * Every disk has a root, {@code /tmp}, {@code /dev}, {@code /etc}, the guest user's home and the JDK's
         * ({@code java.home}), as a fresh Linux machine does.
         */
        final TreeSet<String> dirs =
                new TreeSet<>(List.of("/", "/tmp", "/dev", "/etc", "/home", "/home/guest", "/opt", "/opt/java"));

        {
            for (String device : List.of(NULL, ZERO)) {
                FileState f = new FileState(device);
                f.current = new byte[0];
                f.durable = new byte[0];
                files.put(device, f);
            }
            // Code that finds names for itself (Netty's resolver) reads localhost's address here, and else asks a
            // server.
            FileState hosts = new FileState("/etc/hosts");
            hosts.durable = "127.0.0.1 localhost\n".getBytes(StandardCharsets.UTF_8);
            hosts.current = hosts.durable.clone();
            files.put("/etc/hosts", hosts);
        }

        boolean device(String path) {
            return path.equals(NULL) || path.equals(ZERO);
        }
        /** With strict directories: renames and deletes not yet durable, oldest first. */
        final List<DirChange> pending = new ArrayList<>();
    }

    /** A change to directory entries, durable once each of {@code dirs} is synced; {@code undo} puts back what it changed. */
    private record DirChange(String what, String host, java.util.Set<String> dirs, Runnable undo) {}

    /** The host whose journal a change goes in: the calling thread's (several share a disk under {@code Guest.setHost}). */
    private String journal(Ctx ctx) {
        return machine.world.nodes.node(ctx).host;
    }

    /** Whether data last changed at least {@link MachineConfig.WorldConfig#writebackMillis} ago has reached the disk. */
    private boolean writtenBack(FileState f) {
        long writeback = machine.config.world().writebackMillis();
        return writeback != Long.MAX_VALUE && nowMillis() - f.written >= writeback;
    }

    /** {@link MachineConfig.WorldConfig#directorySync}. */
    private boolean directorySync() {
        return machine.config.world().directorySync();
    }

    private final Map<String, Disk> byHost = new HashMap<>();

    private Disk disk(Ctx ctx) {
        return byHost.computeIfAbsent(machine.world.nodes.node(ctx).diskHost, k -> new Disk());
    }

    /** The calling thread's disk, with the class path's file or directory at {@code path}, if there is one. */
    private Disk disk(Ctx ctx, String path) {
        Disk d = disk(ctx);
        mount(d, path);
        return d;
    }

    /**
     * The class path's directories and jars are on every disk of the run, where the host has them: what {@code
     * getResource(..)}'s URL names is there as a {@link java.io.File} too. They are put there as they are asked about, which
     * nothing in the run can tell. A write changes the run's file, never the host's.
     */
    private void mount(Disk d, String path) {
        if (!d.mounted.add(path) || d.files.containsKey(path) || d.dirs.contains(path)) {
            return;
        }
        String parent = parent(path);
        mount(d, parent); // Even if the class path has no such file: one may be made there.
        ClassPath.Entry entry = classPath().entry(path);
        if (entry == null) {
            return;
        }
        if (!d.dirs.contains(parent)) {
            return; // The run put a file there.
        }
        if (entry.directory()) {
            d.dirs.add(path);
            if (entry.way()) {
                d.ways.add(path);
            }
            return;
        }
        FileState f = new FileState(path);
        f.current = FileState.UNREAD;
        f.durable = FileState.UNREAD;
        f.from = entry;
        d.files.put(path, f);
    }

    /** Whether the file at {@code path}, asked about already, is the class path's, as the host has it. */
    boolean isClassPaths(Ctx ctx, String path) {
        FileState f = disk(ctx, path).files.get(path);
        ClassPath.Entry entry = classPath().entry(path);
        share(f == null || f.from != null ? null : f);
        return entry != null && present(f) && (f.from != null || Arrays.equals(f.current, entry.contents()));
    }

    /** Whether the calling thread's disk has something at {@code path}: no step, for what isn't the program's own asking. */
    boolean has(Ctx ctx, String path) {
        Disk d = disk(ctx, path);
        return d.dirs.contains(path) || present(d.files.get(path));
    }

    /** Mounts what the class path has in the directory {@code path}. */
    private void mountIn(Disk d, String path) {
        for (String name : classPath().names(path)) {
            mount(d, path.equals("/") ? "/" + name : path + "/" + name);
        }
    }

    private ClassPath.Tree tree;

    private ClassPath.Tree classPath() {
        if (tree == null) {
            tree = ClassPath.tree(machine.program.source);
        }
        return tree;
    }

    private String whole(Ctx ctx) {
        return "disk of " + machine.world.nodes.node(ctx).diskHost;
    }

    private String file(Ctx ctx, String path) {
        return whole(ctx) + ":" + path;
    }

    /**
     * {@code op}, touching the contents of {@code f}, or of the file that would be made at {@code path}: a step through
     * an open file and one that finds the file by a path touch the same thing.
     *
     * <p>One gap: two steps that waited while a third thread renamed the file were declared under its names before that,
     * and may share none. A search then takes them for independent.
     */
    private Op touching(Ctx ctx, Op op, FileState f, String path, boolean changes) {
        op = touchingName(ctx, op, path, changes);
        if (f != null) {
            for (String name : f.names) {
                op = touchingName(ctx, op, name, changes);
            }
        }
        return op;
    }

    private Op touchingName(Ctx ctx, Op op, String path, boolean changes) {
        Op.Unsaid contents = new Op.Unsaid("contents of " + file(ctx, path));
        return changes ? op.changing(contents) : op.using(contents);
    }

    /** A step that looks at the file at {@code path}: at what there is, and at that file's contents. */
    private Op looking(Ctx ctx, String what, Disk d, String path) {
        return touching(ctx, Op.use(what, whole(ctx)), d.files.get(path), path, false);
    }

    /** A step that changes the file at {@code path}, or makes it. */
    private Op changing(Ctx ctx, String what, Disk d, String path) {
        return touching(ctx, Op.change(what, whole(ctx)), d.files.get(path), path, true);
    }

    /** A step through an open file that reads its contents. */
    private Op reading(Ctx ctx, String what, OpenFile open) {
        return touching(ctx, Op.use(what, file(ctx, open.path)), open.file, open.path, false);
    }

    /** A step through an open file that changes its contents. */
    private Op writing(Ctx ctx, String what, OpenFile open) {
        return touching(ctx, Op.change(what, file(ctx, open.path)), open.file, open.path, true);
    }

    /** The file that was just opened at {@code path}, in the same step: whatever is at the path later, it is this one. */
    OpenFile opened(Ctx ctx, String path) {
        FileState f = disk(ctx, path).files.get(path);
        return new OpenFile(path, present(f) ? f : null);
    }

    /** What is open, made one with its mappings; {@code IOException} if it is a directory, or a power cut took it. */
    private FileState file(OpenFile open) throws IOException {
        share(open.file);
        if (!present(open.file)) {
            throw new IOException(
                    open.file == null ? "Is a directory" : open.path + ": lost in a power cut while open");
        }
        return open.file;
    }

    /** An absolute path with {@code .} and {@code ..} resolved and no trailing slash. */
    public static String norm(String path) {
        List<String> parts = new ArrayList<>();
        for (String p : path.replace('\\', '/').split("/")) {
            if (p.isEmpty() || p.equals(".")) {
                continue;
            }
            if (p.equals("..")) {
                if (!parts.isEmpty()) {
                    parts.remove(parts.size() - 1);
                }
            } else {
                parts.add(p);
            }
        }
        return "/" + String.join("/", parts);
    }

    private static String parent(String path) {
        int slash = path.lastIndexOf('/');
        return slash <= 0 ? "/" : path.substring(0, slash);
    }

    private static boolean present(FileState f) {
        return f != null && f.current != null;
    }

    /** The file at {@code path}, to be made if it isn't there: then its name is in the calling thread's host's journal. */
    private FileState toMake(Ctx ctx, Disk d, String path) {
        FileState f = d.files.computeIfAbsent(path, k -> new FileState(path));
        if (!present(f)) {
            f.nameIn = journal(ctx);
        }
        return f;
    }

    /** Whether a power cut now leaves some file at its name. */
    private static boolean surelyThere(FileState f) {
        return present(f) && (f.durable != null || f.nameIn == null);
    }

    /** A file the run starts with, synced, its directories made. Not a step: before anything runs. */
    public void provide(String host, String path, byte[] content) {
        Disk d = byHost.computeIfAbsent(host, k -> new Disk());
        for (String p = parent(path); !d.dirs.contains(p); p = parent(p)) {
            d.dirs.add(p);
        }
        FileState f = d.files.computeIfAbsent(path, k -> new FileState(path));
        f.current = content.clone();
        f.durable = content.clone();
        f.nameIn = null;
    }

    /** {@link #provide}, unless the file is there already (written by the run, or provided before). */
    void provideIfAbsent(String host, String path, byte[] content) {
        Disk d = byHost.get(host);
        if (d == null || !d.files.containsKey(path)) {
            provide(host, path, content);
        }
    }

    /** Whether the file isn't there, or is and holds just {@code content}. */
    boolean absentOrHolds(String host, String path, byte[] content) {
        Disk d = byHost.get(host);
        FileState f = d == null ? null : d.files.get(path);
        return f == null || java.util.Arrays.equals(f.current, content);
    }

    /** Puts {@code content} at {@code path} for now, unseen; the result puts back what was there. */
    Runnable substitute(String host, String path, byte[] content) {
        if (byHost.containsKey(host)
                && byHost.get(host).files.containsKey(path)
                && absentOrHolds(host, path, content)) {
            return () -> {};
        }
        boolean had = byHost.containsKey(host);
        FileState was = had ? byHost.get(host).files.remove(path) : null;
        provide(host, path, content);
        return () -> {
            if (was == null) {
                byHost.get(host).files.remove(path);
            } else {
                byHost.get(host).files.put(path, was);
            }
        };
    }

    // ---- contents ----

    /** Opening for writing: creates the file (its directory must exist), empty unless appending. */
    void open(Ctx ctx, String path, boolean append) throws IOException {
        Disk d = disk(ctx, path);
        step(ctx, changing(ctx, "open for writing", d, path), path);
        if (!d.dirs.contains(parent(path))) {
            throw notFound(d, path);
        }
        if (d.dirs.contains(path)) {
            throw new FileNotFoundException(path + " (Is a directory)");
        }
        FileState f = toMake(ctx, d, path);
        if (f.readOnly) {
            throw new FileNotFoundException(path + " (Permission denied)");
        }
        share(f);
        if (f.current == null || !append) {
            f.current = new byte[0];
            f.changed(nowMillis());
        }
    }

    /** The run's name for an open file: what its steps touch, reading or changing where it is and whether it is open. */
    private String name(Ctx ctx, OpenFile open) {
        return machine.names.name(ctx, open);
    }

    void append(Ctx ctx, OpenFile open, byte[] b, int off, int len) throws IOException {
        step(ctx, writing(ctx, "write", open).using(name(ctx, open)));
        open.check();
        machine.memory.arrayRead(ctx, "write", b, off, len);
        appendNow(ctx, open, b, off, len);
    }

    private void appendNow(Ctx ctx, OpenFile open, byte[] b, int off, int len) throws IOException {
        FileState f = file(open);
        if (disk(ctx).device(open.path)) {
            return; // /dev/null: dropped. /dev/zero: nothing to append to an endless run of zeroes.
        }
        byte[] grown = Arrays.copyOf(f.current, f.current.length + len);
        System.arraycopy(b, off, grown, f.current.length, len);
        f.current = grown;
        f.changed(nowMillis());
        share(f);
    }

    /** What the file holds now, from {@code position}, at most {@code len}; -1 at the end. */
    int read(Ctx ctx, OpenFile open, long position, byte[] b, int off, int len) throws IOException {
        step(ctx, reading(ctx, "read", open).using(name(ctx, open)));
        open.check();
        return readNow(null, open, position, b, off, len);
    }

    /** As {@link #read(Ctx, OpenFile, long, byte[], int, int)}, from where {@code open} is, which moves on. */
    int read(Ctx ctx, OpenFile open, byte[] b, int off, int len) throws IOException {
        step(ctx, reading(ctx, "read", open).changing(name(ctx, open)));
        open.check();
        int n = readNow(ctx, open, open.at, b, off, len);
        if (n > 0) {
            open.at += n;
        }
        return n;
    }

    /** @param ctx whose array {@code b} is; null: the run's own */
    private int readNow(Ctx ctx, OpenFile open, long position, byte[] b, int off, int len) throws IOException {
        FileState f = file(open);
        if (open.path.equals(Disk.ZERO)) {
            Arrays.fill(b, off, off + len, (byte) 0);
            return len;
        }
        if (position >= f.current.length) {
            return len == 0 ? 0 : -1;
        }
        int n = (int) Math.min(len, f.current.length - position);
        if (ctx != null) {
            machine.memory.arrayFilled(ctx, "read", b, off, n);
        }
        System.arraycopy(f.current, (int) position, b, off, n);
        return n;
    }

    /** Checks a file can be read: it exists, and isn't a directory. */
    void openRead(Ctx ctx, String path) throws IOException {
        Disk d = disk(ctx, path);
        step(ctx, Op.use("open for reading", whole(ctx)), path);
        if (d.dirs.contains(path)) {
            throw new FileNotFoundException(path + " (Is a directory)");
        }
        if (!present(d.files.get(path))) {
            throw notFound(d, path);
        }
    }

    /** A file's contents as UTF-8 text, or null if there is no such file ({@code Guest.diskRead}). */
    String readText(Ctx ctx, String path) {
        try {
            return isFile(ctx, path) ? new String(readAll(ctx, path), StandardCharsets.UTF_8) : null;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Writes {@code data} as a file's whole contents, as UTF-8 text ({@code Guest.diskWrite}). */
    void writeText(Ctx ctx, String path, String data) {
        try {
            writeAll(ctx, path, data.getBytes(StandardCharsets.UTF_8), REPLACE);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Opens a file and reads it: two steps, as the JDK's. What is at the path in between is another file. */
    byte[] readAll(Ctx ctx, String path) throws IOException {
        Disk d = disk(ctx, path);
        step(ctx, Op.use("open for reading", whole(ctx)), path);
        if (d.dirs.contains(path)) {
            throw new IOException("Is a directory"); // It opens, and then can't be read.
        }
        if (!present(d.files.get(path))) {
            throw missing(d, path);
        }
        OpenFile open = opened(ctx, path);
        step(ctx, reading(ctx, "read", open));
        return file(open).current.clone();
    }

    /** Options for a file's whole contents, whether there is one or not: {@code Files.write}'s when given none. */
    static final java.util.Set<StandardOpenOption> REPLACE =
            java.util.Set.of(StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);

    /**
     * Opens a file as {@code options} say and writes {@code data}, in a step each, as the JDK does: another thread may
     * find the file empty. The JDK writes 8 KiB at a time, so it may find a part of more than that too; here in at most
     * {@link #WRITES} steps, for a large file's sake. With neither {@code APPEND} nor {@code TRUNCATE_EXISTING}, what
     * the file has beyond the data stays.
     */
    void writeAll(Ctx ctx, String path, byte[] data, java.util.Collection<? extends OpenOption> options)
            throws IOException {
        writeAll(ctx, path, data, options, false);
    }

    /** @param programs whether {@code data} is an array of the program's */
    void writeAll(
            Ctx ctx, String path, byte[] data, java.util.Collection<? extends OpenOption> options, boolean programs)
            throws IOException {
        Disk d = disk(ctx, path);
        step(ctx, changing(ctx, "open for writing", d, path), path);
        boolean createNew = options.contains(StandardOpenOption.CREATE_NEW);
        FileState there = d.files.get(path);
        if (createNew && (d.dirs.contains(path) || present(there))) {
            throw new FileAlreadyExistsException(path);
        }
        if (d.dirs.contains(path)) {
            throw isADirectory(path);
        }
        if (!d.dirs.contains(parent(path))
                || !present(there) && !createNew && !options.contains(StandardOpenOption.CREATE)) {
            throw missing(d, path);
        }
        if (present(there) && there.readOnly) {
            throw new java.nio.file.AccessDeniedException(path);
        }
        if (d.device(path)) {
            return; // Written to a device: dropped.
        }
        boolean append = options.contains(StandardOpenOption.APPEND);
        FileState f = toMake(ctx, d, path);
        share(f);
        if (f.current == null || !append && options.contains(StandardOpenOption.TRUNCATE_EXISTING)) {
            f.current = new byte[0];
            f.changed(nowMillis());
            share(f);
        }
        if (data.length == 0) {
            return;
        }
        OpenFile open = opened(ctx, path);
        int most = Math.max(8192, (data.length + WRITES - 1) / WRITES);
        for (int at = 0; at < data.length; at += most) {
            int n = Math.min(most, data.length - at);
            step(ctx, writing(ctx, "write", open));
            if (programs) {
                machine.memory.arrayRead(ctx, "write", data, at, n);
            }
            if (append) {
                appendNow(ctx, open, data, at, n);
            } else {
                writeNow(ctx, open, at, data, at, n);
            }
        }
    }

    private static final int WRITES = 4;

    /** {@code fsync}: what the file holds is what it holds durably. */
    void sync(Ctx ctx, String path) {
        step(ctx, syncing(ctx, path, disk(ctx, path).files.get(path)));
        syncNow(ctx, path, shared(disk(ctx, path), path));
    }

    /** As {@link #sync(Ctx, String)}, through an open file. */
    void sync(Ctx ctx, OpenFile open) throws IOException {
        step(ctx, syncing(ctx, open.path, open.file).using(name(ctx, open)));
        open.check();
        share(open.file);
        syncNow(ctx, open.path, open.file);
    }

    /** What a sync makes so, and a rename asks of the file it replaces: the two don't commute, two syncs do. */
    private Object durable(Ctx ctx) {
        return new Op.Unsaid("what is durable on " + machine.world.nodes.node(ctx).diskHost);
    }

    private Op syncing(Ctx ctx, String path, FileState f) {
        Op op = directorySync() || disk(ctx, path).dirs.contains(path)
                ? Op.change("sync", whole(ctx))
                : Op.change("sync", file(ctx, path)).using(durable(ctx));
        return touching(ctx, op, f, path, true);
    }

    private void syncNow(Ctx ctx, String path, FileState f) {
        Disk d = disk(ctx, path);
        if (f == null && d.dirs.contains(path)) {
            // The directory's entries: the names in it, its renames and deletes are durable now.
            for (Map.Entry<String, FileState> e : d.files.entrySet()) {
                if (e.getValue().nameIn != null && parent(e.getKey()).equals(path)) {
                    e.getValue().nameIn = null;
                }
            }
            for (java.util.Iterator<DirChange> it = d.pending.iterator(); it.hasNext(); ) {
                DirChange c = it.next();
                c.dirs().remove(path);
                if (c.dirs().isEmpty()) {
                    it.remove();
                }
            }
            return;
        }
        if (f != null) {
            byte[] before = f.durable;
            f.durable = f.current == null ? null : f.current.clone();
            if (f.durable != null && (before == null || before.length != f.durable.length)) {
                String mine = journal(ctx);
                // A new or resized file's metadata goes in the journal, after all before it.
                d.pending.removeIf(c -> c.host().equals(mine));
                if (directorySync()) {
                    commitNames(d, mine);
                }
            }
        }
    }

    /** The names of the files that {@code host} made are on the disk. */
    private static void commitNames(Disk d, String host) {
        for (FileState f : d.files.values()) {
            if (host.equals(f.nameIn)) {
                f.nameIn = null;
            }
        }
    }

    /**
     * Opening as {@code open(2)} does, for a channel or a {@code RandomAccessFile}: false, without a change, if
     * there is no such file and {@code create} isn't set.
     *
     * @throws FileAlreadyExistsException with {@code createNew}, if it's there
     * @throws NoSuchFileException if its directory isn't
     */
    boolean openFile(Ctx ctx, String path, boolean create, boolean createNew, boolean truncate) throws IOException {
        Disk d = disk(ctx, path);
        boolean changes = create || createNew || truncate;
        step(
                ctx,
                truncate
                        ? changing(ctx, "open", d, path)
                        : changes ? Op.change("open", whole(ctx)) : Op.use("open", whole(ctx)),
                path);
        if (d.dirs.contains(path)) {
            if (changes) {
                throw isADirectory(path);
            }
            return true; // A directory opened to read, as for syncing it.
        }
        FileState f = d.files.get(path);
        if (present(f)) {
            if (createNew) {
                throw new FileAlreadyExistsException(path);
            }
            if (f.readOnly && (create || truncate)) {
                throw new java.nio.file.AccessDeniedException(path);
            }
            if (truncate) {
                share(f);
                f.current = new byte[0];
                f.changed(nowMillis());
            }
            return true;
        }
        if (!create && !createNew) {
            return false;
        }
        if (!d.dirs.contains(parent(path))) {
            throw missing(d, path);
        }
        FileState made = toMake(ctx, d, path);
        made.current = new byte[0];
        made.changed(nowMillis());
        made.readOnly = false;
        made.execute = 0;
        return true;
    }

    /** What {@code open} says of a directory. */
    static java.nio.file.FileSystemException isADirectory(String path) {
        return new java.nio.file.FileSystemException(path, null, "Is a directory");
    }

    /** Writes at {@code position}, past the end too (the gap reads as zeros). */
    void writeAt(Ctx ctx, OpenFile open, long position, byte[] b, int off, int len) throws IOException {
        step(ctx, writing(ctx, "write", open).using(name(ctx, open)));
        open.check();
        writeNow(ctx, open, position, b, off, len);
    }

    /** As {@link #writeAt(Ctx, OpenFile, long, byte[], int, int)}, where {@code open} is, which moves on. */
    void writeAt(Ctx ctx, OpenFile open, byte[] b, int off, int len) throws IOException {
        step(ctx, writing(ctx, "write", open).changing(name(ctx, open)));
        open.check();
        machine.memory.arrayRead(ctx, "write", b, off, len);
        writeNow(ctx, open, open.at, b, off, len);
        open.at += len;
    }

    private void writeNow(Ctx ctx, OpenFile open, long position, byte[] b, int off, int len) throws IOException {
        String path = open.path;
        FileState f = file(open);
        if (disk(ctx).device(path)) {
            return; // Written to a device: dropped.
        }
        long end = position + len;
        if (end > Integer.MAX_VALUE - 8) {
            throw new IOException(path + ": too large for the simulated disk (" + end + " bytes)");
        }
        if (end > f.current.length) {
            f.current = Arrays.copyOf(f.current, (int) end);
        }
        System.arraycopy(b, off, f.current, (int) position, len);
        f.changed(nowMillis());
        share(f);
    }

    /** Whether {@code open} is. */
    boolean isOpen(Ctx ctx, OpenFile open) {
        step(ctx, Op.use("is it open:", name(ctx, open)));
        return open.open;
    }

    /** Closes it; false if it was closed. */
    boolean close(Ctx ctx, OpenFile open) {
        step(ctx, Op.change("close", name(ctx, open)));
        boolean was = open.open;
        open.open = false;
        return was;
    }

    /** Where an open file's next read or write is. */
    long at(Ctx ctx, OpenFile open) throws IOException {
        step(ctx, Op.use("position of", name(ctx, open)));
        open.check();
        return open.at;
    }

    void seek(Ctx ctx, OpenFile open, long to) throws IOException {
        step(ctx, Op.change("seek", name(ctx, open)));
        open.check();
        open.at = to;
    }

    /** Moves on by {@code n}, not past the file's end; by how much it did. */
    long skip(Ctx ctx, OpenFile open, long n) throws IOException {
        step(ctx, reading(ctx, "skip", open).changing(name(ctx, open)));
        open.check();
        long skipped = Math.max(0, Math.min(n, file(open).current.length - open.at));
        open.at += skipped;
        return skipped;
    }

    /** How many bytes there are from where {@code open} is to the file's end. */
    long available(Ctx ctx, OpenFile open) throws IOException {
        step(ctx, reading(ctx, "available", open).using(name(ctx, open)));
        open.check();
        return Math.max(0, file(open).current.length - open.at);
    }

    /** Cuts a file to {@code size}, if it's longer, and brings {@code open} back to it if it's further. */
    void truncate(Ctx ctx, OpenFile open, long size) throws IOException {
        step(ctx, writing(ctx, "truncate", open).changing(name(ctx, open)));
        open.check();
        truncateNow(open, size);
        open.at = Math.min(open.at, size);
    }

    private void truncateNow(OpenFile open, long size) throws IOException {
        FileState f = file(open);
        if (size < f.current.length) {
            f.current = Arrays.copyOf(f.current, (int) size);
            f.changed(nowMillis());
            share(f);
        }
    }

    /** A file's size, a step on its contents (where {@link #length} is one on what exists). */
    long size(Ctx ctx, OpenFile open) throws IOException {
        step(ctx, reading(ctx, "size of", open).using(name(ctx, open)));
        open.check();
        return file(open).current.length;
    }

    // ---- locks: whole files, held by a process, gone when it is ----

    /** The lock belongs to the file, not its path: with the file deleted and another made there, both can be locked. */
    private Op onLock(Ctx ctx, String what, OpenFile open, boolean changes) {
        String lock = "lock on " + file(ctx, open.path);
        Op op = changes ? Op.change(what, lock) : Op.use(what, lock);
        if (open.file != null) {
            for (String name : open.file.names) {
                Op.Unsaid same = new Op.Unsaid("lock on " + file(ctx, name));
                op = changes ? op.changing(same) : op.using(same);
            }
        }
        return op;
    }

    /**
     * {@code fcntl} locks, whole-file and exclusive (a shared one is taken as exclusive, as the JDK allows): a
     * process holds at most one on a file, and loses it when it dies. With {@code wait}, blocks until it's free;
     * else false if another process has it.
     *
     * @throws java.nio.channels.OverlappingFileLockException if this process holds it already
     * @throws java.nio.channels.ClosedByInterruptException if an interrupt woke the wait (inside {@code FileChannel.lock})
     */
    boolean lock(Ctx ctx, OpenFile open, boolean wait) throws IOException {
        FileState f = file(open);
        Nodes.Node me = machine.world.nodes.node(ctx);
        java.util.function.BooleanSupplier free = () -> {
            Nodes.Node h = f.lockHolder;
            return h == null || !h.alive || h == me;
        };
        if (wait) {
            if (machine.systemCallsOrder(ctx)) {
                machine.drain(ctx);
            }
            // Inside FileChannel.lock, an interruptible channel's operation: an interrupt wakes it
            // (SocketsRt.interruptibly).
            ctx.await(
                    machine.nativeCall(onLock(ctx, "lock", open, true).using(name(ctx, open))),
                    () -> free.getAsBoolean() || machine.world.net.interrupts(ctx),
                    nz.rd.determino.internal.engine.Engine.NEVER);
            machine.world.net.throwIfInterrupted(ctx);
            if (machine.systemCallsOrder(ctx)) {
                machine.systemCall(ctx);
                change(ctx, new Op.Unsaid("lock on " + file(ctx, open.path)), true);
            }
        } else {
            step(ctx, onLock(ctx, "try to lock", open, true).using(name(ctx, open)));
        }
        open.check();
        Nodes.Node h = f.lockHolder;
        if (h == me) {
            throw new java.nio.channels.OverlappingFileLockException();
        }
        if (h != null && h.alive) {
            return false;
        }
        f.lockHolder = me;
        return true;
    }

    /**
     * What an asynchronous channel's {@code lock} does before it waits.
     *
     * @throws java.nio.channels.OverlappingFileLockException if this process holds the lock already
     */
    void checkOverlap(Ctx ctx, OpenFile open) {
        step(ctx, onLock(ctx, "look at", open, false));
        if (open.file != null && open.file.lockHolder == machine.world.nodes.node(ctx)) {
            throw new java.nio.channels.OverlappingFileLockException();
        }
    }

    void unlock(Ctx ctx, OpenFile open) {
        step(ctx, onLock(ctx, "unlock", open, true));
        if (open.file != null && open.file.lockHolder == machine.world.nodes.node(ctx)) {
            open.file.lockHolder = null;
        }
    }

    // ---- what exists ----

    boolean exists(Ctx ctx, String path) {
        Disk d = disk(ctx, path);
        step(ctx, Op.use("look for", whole(ctx)), path);
        return d.dirs.contains(path) || present(d.files.get(path));
    }

    boolean isDirectory(Ctx ctx, String path) {
        Disk d = disk(ctx, path);
        step(ctx, Op.use("look for", whole(ctx)), path);
        return d.dirs.contains(path);
    }

    boolean isFile(Ctx ctx, String path) {
        Disk d = disk(ctx, path);
        step(ctx, Op.use("look for", whole(ctx)), path);
        return present(d.files.get(path));
    }

    /** What to throw for {@code path}, where nothing is: another thing if a file stands where one of its directories should. */
    IOException missing(Ctx ctx, String path) {
        return missing(disk(ctx, path), path);
    }

    /** The same of a move from {@code from}, which names both. */
    IOException missing(Ctx ctx, String from, String to) {
        return throughAFile(disk(ctx, to), to)
                ? new java.nio.file.FileSystemException(from, to, "Not a directory")
                : new NoSuchFileException(from, to, null);
    }

    private static IOException missing(Disk d, String path) {
        return throughAFile(d, path)
                ? new java.nio.file.FileSystemException(path, null, "Not a directory")
                : new NoSuchFileException(path);
    }

    /** The same as a stream says it. */
    FileNotFoundException notFound(Ctx ctx, String path) {
        return notFound(disk(ctx, path), path);
    }

    private static FileNotFoundException notFound(Disk d, String path) {
        return new FileNotFoundException(
                path + (throughAFile(d, path) ? " (Not a directory)" : " (No such file or directory)"));
    }

    private static boolean throughAFile(Disk d, String path) {
        return belowAFile(d, path) != null;
    }

    /** Where {@code path} goes on through a file, itself or the first directory of it that would be in that file; or null. */
    String belowAFile(Ctx ctx, String path) {
        return belowAFile(disk(ctx, path), path);
    }

    private static String belowAFile(Disk d, String path) {
        String below = path;
        String p = parent(path);
        while (!d.dirs.contains(p)) {
            if (present(d.files.get(p))) {
                return below;
            }
            below = p;
            p = parent(p);
        }
        return null;
    }

    /** A file's size, or -1 if there is none. */
    long length(Ctx ctx, String path) {
        Disk d = disk(ctx, path);
        step(ctx, looking(ctx, "size of", d, path), path);
        FileState f = d.files.get(path);
        return present(f) ? f.length() : -1;
    }

    /** Deletes a file or an empty directory: false if there is none, or the directory isn't empty. */
    boolean delete(Ctx ctx, String path) throws IOException {
        Disk d = disk(ctx, path);
        step(ctx, Op.change("delete", whole(ctx)), path);
        if (d.dirs.contains(path)) {
            if (!children(d, path).isEmpty()) {
                throw new DirectoryNotEmptyException(path);
            }
            d.dirs.remove(path);
            return true;
        }
        FileState f = d.files.get(path);
        if (!present(f)) {
            return false;
        }
        f.read();
        String nameWasIn = f.nameIn;
        d.files.put(path, new FileState(path)); // The name goes. The file stays for those that have it open.
        if (directorySync()) {
            d.pending.add(new DirChange(
                    "the delete of " + path, journal(ctx), new java.util.HashSet<>(List.of(parent(path))), () -> {
                        f.current = f.durable == null ? null : f.durable.clone();
                        f.nameIn = nameWasIn;
                        d.files.put(path, f);
                    }));
        }
        return true;
    }

    /** {@code mkdir}: false if it exists, or its parent doesn't. Directories are durable at once. */
    boolean mkdir(Ctx ctx, String path) {
        Disk d = disk(ctx, path);
        step(ctx, Op.change("make directory", whole(ctx)), path);
        if (d.dirs.contains(path) || present(d.files.get(path)) || !d.dirs.contains(parent(path))) {
            return false;
        }
        d.dirs.add(path);
        return true;
    }

    boolean mkdirs(Ctx ctx, String path) {
        Disk d = disk(ctx, path);
        step(ctx, Op.change("make directories", whole(ctx)), path);
        if (d.dirs.contains(path)) {
            return false;
        }
        List<String> chain = new ArrayList<>();
        for (String p = path; !d.dirs.contains(p); p = parent(p)) {
            if (present(d.files.get(p))) {
                return false;
            }
            chain.add(p);
        }
        d.dirs.addAll(chain);
        return true;
    }

    /** The names in a directory, sorted; null if it isn't one. */
    List<String> list(Ctx ctx, String path) {
        Disk d = disk(ctx, path);
        step(ctx, Op.use("list", whole(ctx)), path);
        return d.dirs.contains(path) ? children(d, path) : null;
    }

    private List<String> children(Disk d, String dir) {
        mountIn(d, dir);
        String prefix = dir.equals("/") ? "/" : dir + "/";
        TreeSet<String> names = new TreeSet<>();
        for (String p : d.dirs) {
            if (p.startsWith(prefix)
                    && p.length() > prefix.length()
                    && p.indexOf('/', prefix.length()) < 0
                    && !d.ways.contains(p)) {
                names.add(p.substring(prefix.length()));
            }
        }
        for (Map.Entry<String, FileState> e : d.files.entrySet()) {
            String p = e.getKey();
            if (present(e.getValue()) && p.startsWith(prefix) && p.indexOf('/', prefix.length()) < 0) {
                names.add(p.substring(prefix.length()));
            }
        }
        return new ArrayList<>(names);
    }

    /**
     * Renames a file, replacing what is there: atomic, and durable at once unless {@link MachineConfig.WorldConfig#directorySync} (the
     * file's own contents are as durable as they were).
     */
    boolean rename(Ctx ctx, String from, String to) {
        Disk d = disk(ctx, from);
        mount(d, to);
        step(ctx, Op.change("rename", whole(ctx)).changing(durable(ctx)), from, to);
        if (d.dirs.contains(from) && !from.equals("/")) {
            // A directory, and everything under it: atomic, and durable at once.
            if (!d.dirs.contains(parent(to))
                    || present(d.files.get(to))
                    || to.equals(from)
                    || to.startsWith(from + "/")
                    || d.dirs.contains(to) && !children(d, to).isEmpty()) {
                return false;
            }
            if (classPath().entry(from) != null) {
                Rt.unsupported("renaming " + from + ", a directory of the class path (not modelled)");
            }
            d.dirs.remove(to);
            for (String p : List.copyOf(d.dirs)) {
                if (p.equals(from) || p.startsWith(from + "/")) {
                    d.dirs.remove(p);
                    d.dirs.add(to + p.substring(from.length()));
                }
            }
            for (String p : List.copyOf(d.files.keySet())) {
                if (p.startsWith(from + "/")) {
                    FileState f = d.files.remove(p);
                    String name = to + p.substring(from.length());
                    f.names.add(name);
                    d.files.put(name, f);
                }
            }
            return true;
        }
        FileState f = d.files.get(from);
        if (!present(f) || !d.dirs.contains(parent(to)) || d.dirs.contains(to)) {
            return false;
        }
        FileState replaced = d.files.get(to);
        String nameWasIn = f.nameIn;
        if (surelyThere(replaced) || directorySync()) {
            // Whatever a power cut leaves, a file is there: the old one's name, or, if the journal kept the rename,
            // what is before it.
            f.nameIn = null;
        }
        d.files.remove(from);
        d.files.put(to, f);
        f.names.add(to);
        if (directorySync()) {
            d.pending.add(new DirChange(
                    "the rename of " + from + " to " + to,
                    journal(ctx),
                    new java.util.HashSet<>(List.of(parent(from), parent(to))),
                    () -> {
                        f.nameIn = nameWasIn;
                        d.files.put(from, f);
                        if (replaced != null) {
                            d.files.put(to, replaced);
                        } else {
                            d.files.remove(to);
                        }
                    }));
        }
        return true;
    }

    boolean createNew(Ctx ctx, String path) throws IOException {
        Disk d = disk(ctx, path);
        step(ctx, Op.change("create", whole(ctx)), path);
        if (!d.dirs.contains(parent(path))) {
            throw missing(d, path);
        }
        FileState f = toMake(ctx, d, path);
        if (f.current != null || d.dirs.contains(path)) {
            return false;
        }
        f.current = new byte[0];
        f.changed(nowMillis());
        f.readOnly = false;
        f.execute = 0;
        return true;
    }

    /** A file's time ({@link FileState#modified}); a directory's, which isn't kept, is the run's start; 0 if there is neither. */
    long modified(Ctx ctx, String path) {
        Disk d = disk(ctx, path);
        step(ctx, looking(ctx, "look at", d, path), path);
        FileState f = d.files.get(path);
        return present(f) ? f.modified : d.dirs.contains(path) ? TimeRt.EPOCH_MILLIS : 0;
    }

    boolean setModified(Ctx ctx, String path, long millis) {
        Disk d = disk(ctx, path);
        step(ctx, changing(ctx, "set the time of", d, path), path);
        FileState f = d.files.get(path);
        if (!present(f)) {
            return d.dirs.contains(path);
        }
        f.modified = millis;
        return true;
    }

    /** Whether a file can be written: false if it's read-only or isn't there; a directory can. */
    boolean writable(Ctx ctx, String path) {
        Disk d = disk(ctx, path);
        step(ctx, Op.use("look at", whole(ctx)), path);
        FileState f = d.files.get(path);
        return present(f) ? !f.readOnly : d.dirs.contains(path);
    }

    boolean setReadOnly(Ctx ctx, String path, boolean readOnly) {
        Disk d = disk(ctx, path);
        step(ctx, Op.change("set the mode of", whole(ctx)), path);
        FileState f = d.files.get(path);
        if (!present(f)) {
            return d.dirs.contains(path);
        }
        f.readOnly = readOnly;
        return true;
    }

    /** Whether the owner can run a file, or look in a directory. */
    boolean executable(Ctx ctx, String path) {
        Disk d = disk(ctx, path);
        step(ctx, Op.use("look at", whole(ctx)), path);
        FileState f = d.files.get(path);
        return present(f) ? (f.execute & OWNER) != 0 : d.dirs.contains(path);
    }

    /** Lets {@code who} run a file, or no longer; false if there is no such file. A directory's modes stay as they are. */
    boolean setExecutable(Ctx ctx, String path, boolean executable, int who) {
        Disk d = disk(ctx, path);
        step(ctx, Op.change("set the mode of", whole(ctx)), path);
        FileState f = d.files.get(path);
        if (!present(f)) {
            return d.dirs.contains(path);
        }
        f.execute = executable ? f.execute | who : f.execute & ~who;
        return true;
    }

    /** The modes of a file or a directory just looked at, as {@code rwxr-xr-x}: no step of its own. */
    String modes(Ctx ctx, String path) {
        FileState f = disk(ctx, path).files.get(path);
        if (!present(f)) {
            return "rwxr-xr-x"; // A directory's.
        }
        String others = (f.execute & OTHERS) != 0 ? "r-x" : "r--";
        return (f.readOnly ? "r-" : "rw") + ((f.execute & OWNER) != 0 ? "x" : "-") + others + others;
    }

    /**
     * The pending directory changes of {@code host}'s journal (null: every one on the disk) when it goes down: the
     * oldest of them reached the disk, as many as the oracle says; the rest are undone, newest first.
     */
    private void undoPending(Ctx ctx, Disk d, String host) {
        List<DirChange> mine = d.pending.stream()
                .filter(c -> host == null || c.host().equals(host))
                .toList();
        if (mine.isEmpty()) {
            return;
        }
        int n = mine.size();
        List<String> options = new ArrayList<>();
        for (int keep = n; keep >= 0; keep--) {
            options.add(
                    keep == n
                            ? "all " + n + " reached the disk"
                            : keep == 0
                                    ? "none did"
                                    : "only up to " + mine.get(keep - 1).what());
        }
        int keep = n
                - ctx.choose(
                        "the unsynced directory changes (" + mine.get(0).what() + (n > 1 ? ", ..." : "") + ")",
                        options,
                        0.5);
        for (int i = n - 1; i >= keep; i--) {
            mine.get(i).undo().run();
        }
        d.pending.removeAll(mine);
    }

    /** {@code Guest.powerOff}: a power cut as {@link #powerOff}'s, of the files under {@code dir} alone. */
    void crashUnder(Ctx ctx, String diskHost, String host, String dir) {
        Disk d = byHost.get(diskHost);
        if (d == null) {
            return;
        }
        undoPending(ctx, d, host);
        String prefix = dir.equals("/") ? "/" : dir + "/";
        for (Map.Entry<String, FileState> e : d.files.entrySet()) {
            if (e.getKey().startsWith(prefix)) {
                losePower(ctx, e.getKey(), e.getValue());
            }
        }
    }

    /** A host loses power: each file whose contents weren't synced keeps what the oracle decides, one choice a file. */
    void powerOff(Ctx ctx, String host) {
        Disk d = byHost.get(host);
        if (d == null) {
            return;
        }
        undoPending(ctx, d, null);
        for (Map.Entry<String, FileState> e : d.files.entrySet()) {
            losePower(ctx, host + ":" + e.getKey(), e.getValue());
        }
    }

    /**
     * What a power cut leaves of a file: what it held durably or what it held, as the oracle decides, or of an append half.
     * A file never synced may be there with nothing in it, or not at all, unless its name was on the disk.
     */
    private void losePower(Ctx ctx, String name, FileState f) {
        share(f);
        if (f.current == null || Arrays.equals(f.current, f.durable)) {
            return;
        }
        byte[] synced = f.durable == null ? new byte[0] : f.durable;
        int more = f.current.length - synced.length;
        boolean appended = more > 0 && Arrays.equals(f.current, 0, synced.length, synced, 0, synced.length);
        List<String> fates = new ArrayList<>(List.of("had reached the disk"));
        List<byte[]> left = new ArrayList<>();
        left.add(f.current);
        if (!writtenBack(f)) {
            if (f.durable == null && f.nameIn != null) {
                fates.add("is lost, and the file with it");
                left.add(null);
            }
            if (f.durable != null || f.current.length > 0) {
                fates.add(f.durable == null ? "is lost, the file is empty" : "is lost");
                left.add(synced);
            }
            if (appended && more > 1) {
                fates.add("is torn: half of it had reached the disk");
                left.add(Arrays.copyOf(f.current, synced.length + more / 2));
            }
        }
        int fate = fates.size() == 1
                ? 0
                : ctx.choose(
                        "the unsynced " + (appended && synced.length > 0 ? "appends to " : "write of ") + name,
                        fates,
                        0.5);
        byte[] kept = left.get(fate);
        f.current = kept == null ? null : kept.clone();
        f.durable = kept == null ? null : kept.clone();
        f.nameIn = null;
        share(f);
    }
}
