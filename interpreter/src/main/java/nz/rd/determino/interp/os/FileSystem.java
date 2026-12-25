package nz.rd.determino.interp.os;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import nz.rd.determino.interp.Unmodelled;

/**
 * A file system of the run's own: what programs see of it while the machine runs, and what a loss of power leaves.
 * Rules are the spec's files.md, by number. This class is the part every variant shares; a variant ({@link PosixFiles},
 * {@link Ext4}, {@link Apfs}, {@link Ntfs}) answers the questions at the end of the class, each answer with its rule.
 *
 * <p><b>The view.</b> A tree of directories and files. Every operation here is one step, whole (R1), and the next
 * operation of any thread sees it (R2). A file is apart from its names: an open descriptor keeps the file when its name
 * is taken away or given to another file (R6; R5: a name replaced by rename goes from the old file to the new with no
 * time between). An append finds the end and writes in one step (R4). A file made longer has zeros in the new part
 * (R7).
 *
 * <p><b>The store.</b> Beside what is seen, each file has the content that is in the store, and each directory the
 * entries that are. A write changes what is seen; a sync of the file makes the store's content the seen one (D1) and
 * says nothing of the file's name (D2); close stores nothing (D3). Each change of a name is one or more changes of one
 * directory entry (C1), kept in the order they were made until a sync stores them.
 *
 * <p><b>A crash</b> leaves, of names, the store's entries and those unstored entry changes the variant lets survive;
 * of each file that can then be reached, the store's content or one of the contents it had since (after each write, in
 * order). A file whose removal wasn't stored may be back (C10); a file made and never stored may be gone, or there and
 * empty (C6, M10). Descriptors from before the crash are refused.
 *
 * <p><b>Our reading</b>, where the pages give a rule too fine or too open for this model: a file after a crash is
 * whole at one of the moments between its writes. Left out: blocks of one write stored in part or mixed with old ones
 * (C1 "either half", C4), a write that takes fewer bytes than asked (R3), a device that
 * doesn't do what a flush asks (D6), links (hard and symbolic), permissions and owners, locks (R9, R10), mappings
 * (R11, D4), the order of a directory's listing (here always by name), and time stamps other than the last change of
 * a file's content.
 *
 * <p><b>A disk that fails or is full</b> (the facts page linux-failing-disk.md; rule D7). {@link #failNextWriteOut}:
 * the next time a file's changed content is written out, the disk refuses it. The file then counts as written: what
 * is seen stays, the store keeps the old content, and no later sync writes the lost bytes again; only what is
 * written after the failure reaches the store. Each descriptor that has the file open is told of the failure once, by
 * its next sync, which also stores what it can; a descriptor opened later hears nothing, unless nobody had been told
 * yet. {@link #fill}: from then on a write that would make a file longer is refused, by the write itself. A variant
 * says whether it knows these ({@link #knowsAFailingDisk}); one that doesn't refuses them by name.
 *
 * <p>Our reading: the model has no blocks, so a write after a failure brings its own bytes to the store where a real
 * disk gets the whole 4,096-byte page they are in, lost bytes beside them included (the page's row "100 more
 * bytes"). The failure is one write-out's; a disk that goes on failing, or fails the file system's own records (the
 * page's "Every write fails", where the systems differ), is not here. Nor are: a short write before the refusal of
 * a full disk, the clean pages being dropped while the machine runs (here only a power failure brings the old bytes
 * back), syncfs, mappings.
 */
public abstract class FileSystem {
    /** Why the system refuses an operation. What the program is told of it is the operating system's to say. */
    public enum Why { NO_SUCH_FILE, EXISTS, NOT_A_DIRECTORY, IS_A_DIRECTORY, NOT_EMPTY, DENIED, IN_USE, BAD_DESCRIPTOR, IO_ERROR, AFTER_CRASH, INVALID, NO_SPACE }

    public static final class Refused extends Exception {
        public final Why why;

        public Refused(Why why) {
            super(why.toString());
            this.why = why;
        }
    }

    /** The system's calls that ask for data to be stored: fsync, fdatasync, and the fuller flush some systems have beside them (macOS's F_FULLFSYNC). */
    public enum Sync { FSYNC, FDATASYNC, FULL }

    /**
     * How a file is opened. {@code storeEachWrite}: every write is also a sync (O_SYNC, O_DSYNC; M4).
     * {@code othersMayDelete}: Windows' share-delete mode (R6, M12); elsewhere it changes nothing.
     */
    public record How(boolean read, boolean write, boolean create, boolean exclusive, boolean truncate, boolean append, boolean storeEachWrite, boolean othersMayDelete) {
        public static final How READ = new How(true, false, false, false, false, false, false, false);
    }

    public record Facts(boolean directory, long size, long modifiedMillis, long id) {}

    private static final class Node {
        final long id;
        final boolean directory;
        // A file's content: as seen, as stored, and after each write since it was last stored.
        byte[] seen = new byte[0];
        byte[] stored = new byte[0];
        final List<byte[]> since = new ArrayList<>();
        /** What a sync that doesn't reach the store has handed to the drive ({@link Apfs}); null if nothing. */
        byte[] handedOver;
        /** After a write-out failed: what a write-out would now put in the store, which is no longer what is seen. Null while the two are one. */
        byte[] bound;
        /** How many write-outs of this file have failed, and whether any descriptor has been told of the last. */
        int failures;
        boolean failureHeard;
        // A directory's entries, by the name as the file system compares names.
        TreeMap<String, Entry> entries = new TreeMap<>();
        TreeMap<String, Entry> storedEntries = new TreeMap<>();
        long modifiedMillis;
        /** Windows: deleted while open; the name stays until the last descriptor closes (R6). */
        Node goesFrom;
        String goesAs;

        Node(long id, boolean directory) {
            this.id = id;
            this.directory = directory;
        }
    }

    /** A directory entry: the name as it was given, and the file. */
    private record Entry(String name, Node node) {}

    /** One directory entry set or (entry null) removed. Changes with one {@code unit} are stored together or not at all. */
    private record Change(Node directory, String key, Entry entry, int unit) {}

    private static final class Open {
        final Node node;
        final How how;
        final int boot;
        long position;
        /** How many of the file's failed write-outs this descriptor has been told of, or was opened too late to hear of. */
        int heard;

        Open(Node node, How how, int boot) {
            this.node = node;
            this.how = how;
            this.boot = boot;
            this.heard = node.failureHeard || node.failures == 0 ? node.failures : node.failures - 1;
        }
    }

    private final PathRules paths;
    private final String workingDirectory;
    private final Clock clock;
    private final Node root = new Node(0, true);
    private long nextId = 1;
    private final List<Change> unstored = new ArrayList<>();
    private int units;
    private final Map<Integer, Open> open = new TreeMap<>();
    private int nextDescriptor = 3;
    /** How many times the machine has started. */
    private int boot;
    /** The disk refuses the next write-out of a file's content. */
    private boolean writeOutWillFail;
    /** The disk has no room left. */
    private boolean full;
    /** Linux: a write at a position, on a descriptor opened to append, appends (M13). */
    public boolean appendWinsOverPosition;
    /** Counts every change to what is seen, stored or waiting to be stored: two moments with the same count have the same file system. */
    public long changes;

    /** A file system with these directories in it and stored: the working directory and whatever else the operating system has from the start. */
    protected FileSystem(PathRules paths, Clock clock, String workingDirectory, String... directories) {
        this.paths = paths;
        this.clock = clock;
        this.workingDirectory = workingDirectory;
        List<String> all = new ArrayList<>(List.of(directories));
        all.add(workingDirectory);
        for (String d : all) {
            directories(paths.names(d, workingDirectory));
        }
    }

    /** These directories, one in the other from the root, made and stored where they are not there. */
    private Node directories(List<String> names) {
        Node at = root;
        for (String name : names) {
            Entry e = at.entries.get(key(name));
            if (e == null) {
                e = new Entry(name, new Node(nextId++, true));
                at.entries.put(key(name), e);
                at.storedEntries.put(key(name), e);
            }
            at = e.node;
        }
        return at;
    }

    /**
     * Files the system has from the start that are only put in when first looked for: a file of the JDK's own that
     * few programs open (its time zone data). Until then it is no part of the state, and looking for it puts in the
     * same bytes in every run, so it is as if it had always been there.
     */
    private final Map<String, java.util.function.Supplier<byte[]>> shelf = new java.util.TreeMap<>();

    public void onShelf(String path, java.util.function.Supplier<byte[]> bytes) {
        shelf.put(path, bytes);
    }

    /** Those that were on the shelf at some time: a file that the program has deleted since is not put in again. */
    private final java.util.Set<String> shelved = new java.util.TreeSet<>();

    /** The same for a file that is only known of when the program asks for it. */
    void onShelfOnce(String path, java.util.function.Supplier<byte[]> bytes) {
        if (shelved.add(path)) {
            onShelf(path, bytes);
        }
    }

    /** Told of every path that is looked for, and may put a file on the shelf for it. */
    private java.util.function.Consumer<String> look = path -> { };

    void onLook(java.util.function.Consumer<String> look) {
        this.look = look;
    }

    /** Puts in the file of this path, or, for a directory, those in it. */
    private void fromShelf(String path) {
        look.accept(path);
        for (String in : List.copyOf(shelf.keySet())) {
            if (in.startsWith(path) && in.length() > path.length() && "/\\".indexOf(in.charAt(path.length())) >= 0) {
                putIn(in);
            }
        }
        putIn(path);
    }

    private void putIn(String path) {
        java.util.function.Supplier<byte[]> bytes = shelf.remove(path);
        if (bytes != null) {
            List<String> names = new ArrayList<>(paths.names(path, workingDirectory));
            String name = names.remove(names.size() - 1);
            Node directory = directories(names);
            Node file = new Node(nextId++, false);
            file.seen = bytes.get();
            file.stored = file.seen;
            Entry e = new Entry(name, file);
            directory.entries.put(key(name), e);
            directory.storedEntries.put(key(name), e);
        }
    }

    // ---- names ----

    private String key(String name) {
        return namesDifferByCase() ? name : name.toLowerCase(Locale.ROOT);
    }

    /** A path as its directory and last name. The root has neither. */
    private record Place(Node directory, String name) {}

    private Place place(String path) throws Refused {
        // The directories gone through, from the root, and the name each was reached by: ".." steps back up.
        List<Node> through = new ArrayList<>(List.of(root));
        List<String> by = new ArrayList<>();
        List<String> names = paths.names(path, workingDirectory);
        for (int i = 0; i < names.size(); i++) {
            String name = names.get(i);
            if (name.equals("..")) {
                if (by.size() > 0) {
                    through.remove(through.size() - 1);
                    by.remove(by.size() - 1);
                }
                continue;
            }
            if (i == names.size() - 1) {
                return new Place(through.get(through.size() - 1), name);
            }
            Entry e = through.get(through.size() - 1).entries.get(key(name));
            if (e == null) {
                throw new Refused(Why.NO_SUCH_FILE);
            }
            if (!e.node.directory) {
                throw new Refused(Why.NOT_A_DIRECTORY);
            }
            through.add(e.node);
            by.add(name);
        }
        return by.isEmpty() ? new Place(null, null) : new Place(through.get(through.size() - 2), by.get(by.size() - 1));
    }

    private Node find(String path) {
        fromShelf(path);
        try {
            Place p = place(path);
            if (p.directory == null) {
                return root;
            }
            Entry e = p.directory.entries.get(key(p.name));
            return e == null ? null : e.node;
        } catch (Refused e) {
            return null;
        }
    }

    private Node existing(String path) throws Refused {
        Node n = find(path);
        if (n == null) {
            place(path); // it may have another reason
            throw new Refused(Why.NO_SUCH_FILE);
        }
        return n;
    }

    private void set(Node directory, String name, Node node, int unit) {
        Entry e = node == null ? null : new Entry(name, node);
        if (e == null) {
            directory.entries.remove(key(name));
        } else {
            directory.entries.put(key(name), e);
        }
        changes++;
        unstored.add(new Change(directory, key(name), e, unit));
    }

    private boolean held(Node n, boolean withoutLeave) {
        for (Open o : open.values()) {
            if (o.node == n && o.boot == boot && !(withoutLeave && o.how.othersMayDelete)) {
                return true;
            }
        }
        return false;
    }

    /** What is known of the file at the path, or null if there is none. */
    public Facts facts(String path) {
        Node n = find(path);
        return n == null ? null : new Facts(n.directory, n.seen.length, n.modifiedMillis, n.id);
    }

    /** The same, or the reason why there is nothing by this name. */
    public Facts existingFacts(String path) throws Refused {
        Node n = existing(path);
        return new Facts(n.directory, n.seen.length, n.modifiedMillis, n.id);
    }

    /** Of an open file. */
    public Facts facts(int fd) throws Refused {
        Node n = descriptor(fd).node;
        return new Facts(n.directory, n.seen.length, n.modifiedMillis, n.id);
    }

    public void makeDirectory(String path) throws Refused {
        Place p = place(path);
        if (p.directory == null || p.directory.entries.containsKey(key(p.name))) {
            throw new Refused(Why.EXISTS);
        }
        Node n = new Node(nextId++, true);
        n.modifiedMillis = clock.wallMillisNow();
        set(p.directory, p.name, n, ++units);
    }

    /** The names in a directory, as they were given, ordered by name. */
    public List<String> list(String path) throws Refused {
        Node n = existing(path);
        if (!n.directory) {
            throw new Refused(Why.NOT_A_DIRECTORY);
        }
        List<String> names = new ArrayList<>();
        for (Entry e : n.entries.values()) {
            names.add(e.name);
        }
        return names;
    }

    private final Map<Long, java.util.ArrayDeque<String>> listings = new TreeMap<>();
    private long nextListing = 1;

    /** Begins reading a directory name by name: a handle. Our reading: the names are those there at this moment (what a reader sees of later changes is unspecified). */
    public long openListing(String path) throws Refused {
        listings.put(nextListing, new java.util.ArrayDeque<>(list(path)));
        return nextListing++;
    }

    /** The next name, or null at the end. */
    public String nextListed(long listing) {
        java.util.ArrayDeque<String> names = listings.get(listing);
        return names == null ? null : names.poll();
    }

    public void closeListing(long listing) {
        listings.remove(listing);
    }

    /** A directory by its "." can't be removed, nor given another name (rmdir, rename: EINVAL, EBUSY). */
    private static boolean endsInADot(String path) {
        return path.equals(".") || path.endsWith("/.");
    }

    /** Takes the name away: of a file, or of a directory with nothing in it. The file itself lives while a descriptor has it (R6). */
    public void remove(String path) throws Refused {
        if (endsInADot(path)) {
            throw new Refused(Why.INVALID);
        }
        Place p = place(path);
        Entry e = p.directory == null ? null : p.directory.entries.get(key(p.name));
        if (e == null) {
            throw new Refused(p.directory == null ? Why.DENIED : Why.NO_SUCH_FILE);
        }
        if (e.node.directory && !e.node.entries.isEmpty()) {
            throw new Refused(Why.NOT_EMPTY);
        }
        if (openFilesKeepTheirNames()) {
            if (held(e.node, true)) {
                throw new Refused(Why.IN_USE);
            }
            if (held(e.node, false) && aDeleteWaitsForTheLastClose()) {
                e.node.goesFrom = p.directory;
                e.node.goesAs = e.name;
                return;
            }
        }
        set(p.directory, e.name, null, ++units);
    }

    /**
     * Gives the file another name. If the new name has a file, then with {@code replace} it is replaced, and at every
     * moment the name has the old file or the new (R5); without, the call is refused.
     */
    public void rename(String from, String to, boolean replace) throws Refused {
        Place f = place(from);
        Place t = place(to);
        if (endsInADot(from) || endsInADot(to)) {
            throw new Refused(Why.IN_USE);
        }
        Entry moved = f.directory == null ? null : f.directory.entries.get(key(f.name));
        if (moved == null) {
            throw new Refused(Why.NO_SUCH_FILE);
        }
        if (t.directory == null) {
            throw new Refused(Why.EXISTS);
        }
        Entry target = t.directory.entries.get(key(t.name));
        boolean sameEntry = f.directory == t.directory && key(f.name).equals(key(t.name));
        if (target != null && target.node == moved.node && !sameEntry) {
            return;
        }
        for (Node above = t.directory; moved.node.directory && above != null; above = parentOf(above)) {
            if (above == moved.node) {
                throw new Refused(Why.INVALID);
            }
        }
        if (target != null && !sameEntry) {
            if (!replace) {
                throw new Refused(Why.EXISTS);
            }
            if (target.node.directory != moved.node.directory) {
                throw new Refused(target.node.directory ? Why.IS_A_DIRECTORY : Why.NOT_A_DIRECTORY);
            }
            if (!target.node.entries.isEmpty()) {
                throw new Refused(Why.NOT_EMPTY);
            }
        }
        if (target != null && !sameEntry && held(target.node, false) && !anOpenFileCanBeReplaced()) {
            throw new Refused(Why.DENIED);
        }
        if (moved.node.directory && !aDirectoryWithOpenFilesCanBeRenamed() && hasOpenFiles(moved.node)) {
            throw new Refused(Why.DENIED);
        }
        if (openFilesKeepTheirNames() && (held(moved.node, true) || target != null && held(target.node, true))) {
            throw new Refused(Why.IN_USE);
        }
        if (target != null && target.node.goesFrom != null) {
            throw new Refused(Why.DENIED);
        }
        if (target != null && !sameEntry && aReplaceRemovesTheOldFileFirst()) {
            changes++;
            unstored.add(new Change(t.directory, key(t.name), null, ++units));
        }
        int unit = ++units;
        set(t.directory, t.name, moved.node, unit);
        if (!sameEntry) {
            set(f.directory, f.name, null, aRenameIsStoredWhole() ? unit : ++units);
        }
    }

    private boolean hasOpenFiles(Node directory) {
        for (Entry e : directory.entries.values()) {
            if (e.node.directory ? hasOpenFiles(e.node) : held(e.node, false)) {
                return true;
            }
        }
        return false;
    }

    private Node parentOf(Node directory) {
        return parentOf(root, directory);
    }

    private static Node parentOf(Node from, Node sought) {
        for (Entry e : from.entries.values()) {
            if (e.node == sought) {
                return from;
            }
            Node deeper = e.node.directory ? parentOf(e.node, sought) : null;
            if (deeper != null) {
                return deeper;
            }
        }
        return null;
    }

    public void setModified(String path, long millis) throws Refused {
        existing(path).modifiedMillis = millis;
    }

    public void setModified(int fd, long millis) throws Refused {
        descriptor(fd).node.modifiedMillis = millis;
    }

    // ---- open files ----

    /** Opens the file at the path, making it first if {@code how} says so and it is not there (R8: with {@code exclusive}, finding it absent and making it are one step): the descriptor. */
    public int open(String path, How how) throws Refused {
        Place p = place(path);
        Entry e = p.directory == null ? new Entry("", root) : p.directory.entries.get(key(p.name));
        Node n;
        if (e == null) {
            if (!how.create) {
                throw new Refused(Why.NO_SUCH_FILE);
            }
            n = new Node(nextId++, false);
            n.modifiedMillis = clock.wallMillisNow();
            set(p.directory, p.name, n, ++units);
        } else {
            n = e.node;
            if (how.create && how.exclusive) {
                throw new Refused(Why.EXISTS);
            }
            if (n.goesFrom != null) {
                throw new Refused(Why.DENIED);
            }
            if (n.directory && how.write) {
                throw new Refused(Why.IS_A_DIRECTORY);
            }
            if (n.directory && !aDirectoryCanBeOpened()) {
                throw new Refused(Why.DENIED);
            }
            if (how.truncate && how.write && n.seen.length > 0) {
                changed(n, was -> new byte[0]);
            }
        }
        open.put(nextDescriptor, new Open(n, how, boot));
        return nextDescriptor++;
    }

    private Open descriptor(int fd) throws Refused {
        Open o = open.get(fd);
        if (o == null) {
            throw new Refused(Why.BAD_DESCRIPTOR);
        }
        if (o.boot != boot) {
            throw new Refused(Why.AFTER_CRASH);
        }
        return o;
    }

    private Open file(int fd) throws Refused {
        Open o = descriptor(fd);
        if (o.node.directory) {
            throw new Refused(Why.IS_A_DIRECTORY);
        }
        return o;
    }

    /** Whether the number is a descriptor of this file system's (and not, say, a socket's). */
    public boolean has(int fd) {
        return open.containsKey(fd);
    }

    /** The file a descriptor has, as a number that no other file has; -1 if it has none. For saying what an operation touches. */
    public long fileOf(int fd) {
        Open o = open.get(fd);
        return o == null ? -1 : o.node.id;
    }

    /** Whether every write on this descriptor goes to the file's end. */
    public boolean appends(int fd) {
        Open o = open.get(fd);
        return o != null && o.how.append;
    }

    public boolean isDirectory(int fd) throws Refused {
        return descriptor(fd).node.directory;
    }

    /** The file's content changes: what is seen, and what a write-out would store, which is the same unless a write-out has failed. */
    private void changed(Node n, java.util.function.UnaryOperator<byte[]> change) {
        changes++;
        n.seen = change.apply(n.seen);
        if (n.bound != null) {
            n.bound = change.apply(n.bound);
        }
        n.since.add(toStore(n));
        n.modifiedMillis = clock.wallMillisNow();
    }

    private static byte[] toStore(Node n) {
        return n.bound != null ? n.bound : n.seen;
    }

    private void put(Open o, long at, byte[] bytes) throws Refused {
        if (!o.how.write) {
            throw new Refused(Why.BAD_DESCRIPTOR);
        }
        if (full && at + bytes.length > o.node.seen.length) {
            throw new Refused(Why.NO_SPACE); // linux-failing-disk.md "A full disk": the write says it; old bytes can still be overwritten in place
        }
        changed(o.node, was -> {
            byte[] c = Arrays.copyOf(was, (int) Math.max(was.length, at + bytes.length));
            System.arraycopy(bytes, 0, c, (int) at, bytes.length);
            return c;
        });
        if (o.how.storeEachWrite) {
            sync(o, Sync.FSYNC);
        }
    }

    /** Writes at the descriptor's position, or at the end if it was opened to append (R4), and moves the position past what was written. */
    public void write(int fd, byte[] bytes) throws Refused {
        Open o = file(fd);
        long at = o.how.append ? o.node.seen.length : o.position;
        put(o, at, bytes);
        o.position = at + bytes.length;
    }

    /** Writes at a position of the caller's; the descriptor's own stays. */
    public void writeAt(int fd, long at, byte[] bytes) throws Refused {
        Open o = file(fd);
        put(o, o.how.append && appendWinsOverPosition ? o.node.seen.length : at, bytes);
    }

    private static byte[] part(Node n, long at, int max) {
        int count = (int) Math.max(0, Math.min(max, n.seen.length - at));
        return count == 0 ? new byte[0] : Arrays.copyOfRange(n.seen, (int) at, (int) at + count);
    }

    /** Up to {@code max} bytes from the descriptor's position, which moves past them; none at the end. */
    public byte[] read(int fd, int max) throws Refused {
        Open o = file(fd);
        byte[] out = part(o.node, o.position, max);
        o.position += out.length;
        return out;
    }

    public byte[] readAt(int fd, long at, int max) throws Refused {
        return part(file(fd).node, at, max);
    }

    /** How far the open descriptors stand in their files, as one number. */
    public long positions() {
        long sum = 0;
        for (Map.Entry<Integer, Open> e : open.entrySet()) {
            sum += (31L * e.getKey() + 1) * e.getValue().position;
        }
        return sum;
    }

    public long position(int fd) throws Refused {
        return descriptor(fd).position;
    }

    public void seek(int fd, long position) throws Refused {
        if (position < 0) {
            throw new Refused(Why.INVALID);
        }
        descriptor(fd).position = position;
    }

    public long size(int fd) throws Refused {
        return descriptor(fd).node.seen.length;
    }

    /** Makes the file this long: cut, or filled with zeros (R7). The position stays. */
    public void setSize(int fd, long size) throws Refused {
        Open o = file(fd);
        if (!o.how.write || size < 0) {
            throw new Refused(Why.INVALID);
        }
        if (size != o.node.seen.length) {
            changed(o.node, was -> Arrays.copyOf(was, (int) size));
        }
    }

    /** Stores nothing (D3). Of a descriptor from before a crash there is nothing left to close. */
    public void close(int fd) {
        Open o = open.remove(fd);
        if (o != null && o.boot == boot && o.node.goesFrom != null && !held(o.node, false)) {
            set(o.node.goesFrom, o.node.goesAs, null, ++units);
            o.node.goesFrom = null;
        }
    }

    // ---- the store ----

    public void sync(int fd, Sync how) throws Refused {
        sync(descriptor(fd), how);
    }

    private void sync(Open o, Sync how) throws Refused {
        Node n = o.node;
        if (!aSyncReachesTheStore(how, o.how.write)) {
            if (!n.directory) {
                changes++;
                n.handedOver = toStore(n);
            }
            return;
        }
        if (!n.directory) {
            if (writeOutWillFail && !n.since.isEmpty()) {
                // D7: the disk refuses the write-out. The file counts as written all the same: nothing will write these bytes again.
                changes++;
                writeOutWillFail = false;
                n.bound = n.stored;
                n.since.clear();
                n.failures++;
                n.failureHeard = false;
            } else {
                store(n, toStore(n));
            }
        }
        // Which name changes go to the store with it: all; or, of this directory's, those up to its last (in order), or its own alone.
        List<Change> now = new ArrayList<>();
        int last = -1;
        for (int i = 0; i < unstored.size(); i++) {
            Change c = unstored.get(i);
            if (c.directory == n || !n.directory && aSyncOfAFileStoresItsName() && c.entry != null && c.entry.node == n) {
                last = i;
            }
        }
        while (last >= 0 && last + 1 < unstored.size() && unstored.get(last + 1).unit == unstored.get(last).unit) {
            last++; // a change is stored with the rest of its unit
        }
        for (int i = 0; i < unstored.size(); i++) {
            Change c = unstored.get(i);
            if (aSyncStoresEveryName() || (namesAreStoredInOrder() ? i <= last : inUnitWith(c, n))) {
                now.add(c);
            }
        }
        for (Change c : now) {
            apply(c, c.directory.storedEntries);
        }
        changes++;
        unstored.removeAll(now);
        if (aSyncStoresWhatWasHandedOver()) {
            handedOver(root);
        }
        if (!n.directory && o.heard < n.failures) {
            // D7: each descriptor is told once, and the next sync through it says all is well.
            changes++;
            o.heard = n.failures;
            n.failureHeard = true;
            throw new Refused(Why.IO_ERROR);
        }
    }

    /** The disk refuses the next write-out of a file's changed content (see the class's account). */
    public void failNextWriteOut() {
        if (!knowsAFailingDisk()) {
            throw new Unmodelled("a disk that refuses a write, on " + getClass().getSimpleName() + " (what a program is then told was measured on Linux only: linux-failing-disk.md)");
        }
        changes++;
        writeOutWillFail = true;
    }

    /** The disk has no room from now on. */
    public void fill() {
        if (!knowsAFailingDisk()) {
            throw new Unmodelled("a full disk, on " + getClass().getSimpleName() + " (what a program is then told was measured on Linux only: linux-failing-disk.md)");
        }
        changes++;
        full = true;
    }

    /** Whether a change belongs to a unit that has a change in the directory. */
    private boolean inUnitWith(Change c, Node directory) {
        for (Change other : unstored) {
            if (other.unit == c.unit && other.directory == directory) {
                return true;
            }
        }
        return false;
    }

    private void handedOver(Node directory) {
        for (Entry e : directory.entries.values()) {
            if (e.node.directory) {
                handedOver(e.node);
            } else if (e.node.handedOver != null) {
                store(e.node, e.node.handedOver);
            }
        }
    }

    /** The content is in the store: of what the file was since, only what came after this content is left. */
    private void store(Node n, byte[] content) {
        changes++;
        n.stored = content;
        n.handedOver = null;
        int at = n.since.lastIndexOf(content);
        if (at >= 0) {
            n.since.subList(0, at + 1).clear();
        } else if (content == toStore(n)) {
            n.since.clear();
        }
        if (n.bound != null && Arrays.equals(n.stored, n.seen)) {
            n.bound = null; // the store has caught up with what is seen
        }
    }

    private static void apply(Change c, TreeMap<String, Entry> entries) {
        if (c.entry == null) {
            entries.remove(c.key);
        } else {
            entries.put(c.key, c.entry);
        }
    }

    // ---- a crash ----

    /** One thing a crash may leave of the names: each directory's entries, and the files that can be reached, each with the contents it may have. */
    private record Left(Map<Node, TreeMap<String, Entry>> entries, List<Node> files, List<List<byte[]>> contents, int count) {}

    private List<Left> mayBeLeft() {
        List<List<Change>> unitsInOrder = new ArrayList<>();
        for (Change c : unstored) {
            if (unitsInOrder.isEmpty() || unitsInOrder.get(unitsInOrder.size() - 1).get(0).unit != c.unit) {
                unitsInOrder.add(new ArrayList<>());
            }
            unitsInOrder.get(unitsInOrder.size() - 1).add(c);
        }
        int n = unitsInOrder.size();
        List<long[]> kept = new ArrayList<>();
        if (namesAreStoredInOrder()) {
            for (int i = 0; i <= n; i++) {
                kept.add(new long[] {(1L << i) - 1});
            }
        } else {
            if (n > 12) {
                throw new Unmodelled("a crash with more than 12 name changes not stored, on a file system that may keep any of them");
            }
            for (long mask = 0; mask < 1L << n; mask++) {
                kept.add(new long[] {mask});
            }
        }
        Map<String, Left> bySignature = new LinkedHashMap<>();
        for (long[] mask : kept) {
            Map<Node, TreeMap<String, Entry>> entries = new IdentityHashMap<>();
            for (int i = 0; i < n; i++) {
                if ((mask[0] >> i & 1) != 0) {
                    for (Change c : unitsInOrder.get(i)) {
                        apply(c, entries.computeIfAbsent(c.directory, d -> new TreeMap<>(d.storedEntries)));
                    }
                }
            }
            List<Node> files = new ArrayList<>();
            StringBuilder signature = new StringBuilder();
            walk(root, entries, files, signature);
            List<List<byte[]>> contents = new ArrayList<>();
            int count = 1;
            for (Node f : files) {
                List<byte[]> distinct = new ArrayList<>();
                for (byte[] c : contentsACrashMayLeave(f.stored, f.since)) {
                    if (distinct.stream().noneMatch(d -> Arrays.equals(d, c))) {
                        distinct.add(c);
                    }
                }
                contents.add(distinct);
                count = Math.multiplyExact(count, distinct.size());
            }
            bySignature.putIfAbsent(signature.toString(), new Left(entries, files, contents, count));
        }
        return new ArrayList<>(bySignature.values());
    }

    private static void walk(Node directory, Map<Node, TreeMap<String, Entry>> entries, List<Node> files, StringBuilder signature) {
        signature.append('{');
        for (Entry e : entries.getOrDefault(directory, directory.storedEntries).values()) {
            signature.append(e.name).append('#').append(e.node.id);
            if (e.node.directory) {
                walk(e.node, entries, files, signature);
            } else if (!files.contains(e.node)) {
                files.add(e.node);
            }
            signature.append(',');
        }
        signature.append('}');
    }

    /** How many different states a crash now may leave. */
    public int crashChoices() {
        int n = 0;
        for (Left l : mayBeLeft()) {
            n = Math.addExact(n, l.count);
        }
        return n;
    }

    /** The machine stops and starts again, with the {@code choice}th of the states a crash may leave. */
    public void crash(int choice) {
        for (Left l : mayBeLeft()) {
            if (choice >= l.count) {
                choice -= l.count;
                continue;
            }
            for (int i = 0; i < l.files.size(); i++) {
                Node f = l.files.get(i);
                List<byte[]> options = l.contents.get(i);
                f.seen = f.stored = options.get(choice % options.size());
                choice /= options.size();
                f.since.clear();
                f.handedOver = null;
                f.bound = null;
                f.failures = 0;
            }
            restart(root, l.entries);
            changes++;
            unstored.clear();
            writeOutWillFail = false;
            boot++;
            return;
        }
        throw new IllegalArgumentException("no such crash");
    }

    private static void restart(Node directory, Map<Node, TreeMap<String, Entry>> entries) {
        directory.storedEntries = entries.getOrDefault(directory, directory.storedEntries);
        directory.entries = new TreeMap<>(directory.storedEntries);
        for (Entry e : directory.entries.values()) {
            e.node.goesFrom = null;
            if (e.node.directory) {
                restart(e.node, entries);
            }
        }
    }

    // ---- what a variant says ----

    /** Whether "a" and "A" are two names. */
    protected abstract boolean namesDifferByCase();

    /** Whether this call, on a descriptor that can or cannot write, puts the file's content (or a directory's entries) in the store. */
    protected abstract boolean aSyncReachesTheStore(Sync how, boolean writable);

    /** Whether a sync that reaches the store stores every name change so far, whichever file or directory it was called on. */
    protected abstract boolean aSyncStoresEveryName();

    /** Where name changes are stored in order: whether a sync of a file stores them up to the last that gave this file a name. */
    protected boolean aSyncOfAFileStoresItsName() {
        return false;
    }

    /** Whether a sync that reaches the store also stores what earlier, weaker syncs of other files handed to the drive. */
    protected boolean aSyncStoresWhatWasHandedOver() {
        return false;
    }

    /** Whether name changes reach the store in the order they were made: then a crash leaves the first so many of them. If not, any of them. */
    protected abstract boolean namesAreStoredInOrder();

    /** Whether a rename's two entry changes (the new name made, the old removed) are stored both or neither. */
    protected abstract boolean aRenameIsStoredWhole();

    /** Whether, in the store, a rename onto a name first removes the old file's entry: then a crash may leave no file at the name. */
    protected boolean aReplaceRemovesTheOldFileFirst() {
        return false;
    }

    /** Windows: whether a file that is open keeps its name, a delete or rename being refused or put off (R6). */
    protected boolean openFilesKeepTheirNames() {
        return false;
    }

    /** Where open files keep their names: whether a delete that is let through leaves the name in place until the last descriptor closes. */
    protected boolean aDeleteWaitsForTheLastClose() {
        return false;
    }

    /** Whether a rename may replace a file that some descriptor has open. */
    protected boolean anOpenFileCanBeReplaced() {
        return true;
    }

    /** Whether a directory can be renamed while a file somewhere in it is open. */
    protected boolean aDirectoryWithOpenFilesCanBeRenamed() {
        return true;
    }

    /** Whether it is known what this file system tells a program when the disk refuses a write-out or is full (D7). */
    protected boolean knowsAFailingDisk() {
        return false;
    }

    /** Whether a directory can be opened to be synced (M9). */
    protected boolean aDirectoryCanBeOpened() {
        return true;
    }

    /** The contents a crash may leave of a file, given the stored one and those it had since, in order. */
    protected List<byte[]> contentsACrashMayLeave(byte[] stored, List<byte[]> since) {
        List<byte[]> all = new ArrayList<>();
        all.add(stored);
        all.addAll(since);
        return all;
    }

    /** The whole tree as seen and as stored, what has not been stored, what is open or being listed, and the numbers to be given out next. */
    public void state(nz.rd.determino.interp.Digest d) {
        java.util.Set<Node> met = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        d.named("next file id").add(nextId).named("units of change").add(units).named("next descriptor").add(nextDescriptor).named("boot").add(boot);
        d.named("append wins over position").add(appendWinsOverPosition).named("next write-out fails").add(writeOutWillFail).named("full").add(full);
        d.in("root");
        state(root, met, d);
        d.out();
        d.named("the program's files that it has asked for").add(shelved.toString());
        d.named("changes not stored").add(unstored.size());
        int k = 0;
        for (Change c : unstored) {
            d.in("change not stored", k++);
            d.in("in directory");
            state(c.directory, met, d);
            d.out();
            d.named("key").add(c.key).named("unit").add(c.unit).named("name").add(c.entry == null ? null : c.entry.name);
            d.in("to");
            state(c.entry == null ? null : c.entry.node, met, d);
            d.out().out();
        }
        d.named("open").add(open.size());
        for (Map.Entry<Integer, Open> e : open.entrySet()) {
            d.in("descriptor", e.getKey());
            d.named("number").add(e.getKey()).named("how").add(e.getValue().how.toString()).named("boot").add(e.getValue().boot);
            d.named("position").add(e.getValue().position).named("heard of the failure").add(e.getValue().heard);
            state(e.getValue().node, met, d);
            d.out();
        }
        d.named("next listing").add(nextListing).named("listings").add(listings.size());
        for (Map.Entry<Long, java.util.ArrayDeque<String>> e : listings.entrySet()) {
            d.in("listing", e.getKey());
            d.named("number").add(e.getKey()).named("names left").add(e.getValue().size());
            for (String name : e.getValue()) {
                d.add(name);
            }
            d.out();
        }
    }

    /** A file or directory, in full where first met and by its id after: a file with two names is one file. */
    private void state(Node n, java.util.Set<Node> met, nz.rd.determino.interp.Digest d) {
        if (n == null) {
            d.named("file").add(-1);
            return;
        }
        d.named("file id").add(n.id);
        if (!met.add(n)) {
            return;
        }
        d.named("directory").add(n.directory).named("seen").add(n.seen).named("stored").add(n.stored).named("handed to the drive").add(n.handedOver);
        d.named("a write-out would store").add(n.bound).named("failed write-outs").add(n.failures).named("failure heard").add(n.failureHeard);
        d.named("modified").add(n.modifiedMillis).named("goes as").add(n.goesAs).named("contents since stored").add(n.since.size());
        d.named("which of them was handed over").add(n.since.lastIndexOf(n.handedOver)); // where two have the same bytes: see store
        for (byte[] b : n.since) {
            d.add(b);
        }
        d.in("goes from");
        state(n.goesFrom, met, d);
        d.out();
        boolean stored = false;
        for (TreeMap<String, Entry> entries : List.of(n.entries, n.storedEntries)) {
            d.named(stored ? "entries stored" : "entries").add(entries.size());
            for (Map.Entry<String, Entry> e : entries.entrySet()) {
                d.in(stored ? "stored" : "name", e.getValue().name);
                d.named("key").add(e.getKey()).named("name").add(e.getValue().name);
                state(e.getValue().node, met, d);
                d.out();
            }
            stored = true;
        }
    }
}
