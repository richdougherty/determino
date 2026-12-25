package determino.replace.java.nio.channels;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.NonReadableChannelException;
import java.nio.channels.NonWritableChannelException;
import java.nio.channels.ReadableByteChannel;
import java.nio.channels.WritableByteChannel;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileAttribute;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import nz.rd.determino.internal.sandbox.FilesRt;
import nz.rd.determino.internal.sandbox.JdkCallsRt;
import nz.rd.determino.internal.sandbox.OpenFile;

/**
 * The guest's {@code java.nio.channels.FileChannel} in the sandbox: a file on the host's disk, read and
 * written at a position. {@code force} is fsync; locks are whole-file and held by the process ({@link FileLock});
 * {@code map} shares the file's page cache. The channel follows the file's name, not an
 * inode: a file renamed or deleted under an open channel isn't its file any more.
 *
 * <p>A program may have a subclass of its own, over what it likes (H2's and Jimfs's files in memory). That one has no
 * file here: it overrides what the JDK's class leaves abstract, and this class only opens and closes it.
 */
public class FileChannel
        implements java.nio.channels.SeekableByteChannel,
                java.nio.channels.GatheringByteChannel,
                java.nio.channels.ScatteringByteChannel,
                java.nio.channels.InterruptibleChannel {
    private final boolean readable;
    private final boolean writable;
    private final boolean append;
    private final boolean syncEachWrite;
    private final OpenFile file;
    private final List<FileLock> locks = new java.util.ArrayList<>();
    /** Of a program's own channel, whose {@link #file} is null. */
    private final Object closeLock = new Object();

    private volatile boolean ownClosed;

    /** For a program's own subclass. */
    protected FileChannel() {
        this(true, true, false, false, null);
    }

    /** For the stand-in streams and {@code RandomAccessFile}: a channel over a file they opened, sharing its position. */
    public FileChannel(boolean readable, boolean writable, boolean append, boolean syncEachWrite, OpenFile file) {
        this.readable = readable;
        this.writable = writable;
        this.append = append;
        this.syncEachWrite = syncEachWrite;
        this.file = file;
    }

    public static FileChannel open(Path path, OpenOption... options) throws IOException {
        return open(path, new HashSet<>(List.of(options)));
    }

    public static FileChannel open(Path path, Set<? extends OpenOption> options, FileAttribute<?>... attrs)
            throws IOException {
        boolean append = options.contains(StandardOpenOption.APPEND);
        boolean write = append || options.contains(StandardOpenOption.WRITE);
        boolean read = options.contains(StandardOpenOption.READ) || !write;
        if (append
                && (read && options.contains(StandardOpenOption.READ)
                        || options.contains(StandardOpenOption.TRUNCATE_EXISTING))) {
            throw new IllegalArgumentException(
                    (options.contains(StandardOpenOption.READ) ? "READ + APPEND" : "APPEND + TRUNCATE_EXISTING")
                            + " not allowed");
        }
        String p = FilesRt.path(path.toString());
        boolean createNew = write && options.contains(StandardOpenOption.CREATE_NEW);
        boolean create = write && options.contains(StandardOpenOption.CREATE);
        boolean truncate = write && options.contains(StandardOpenOption.TRUNCATE_EXISTING);
        if (!FilesRt.openFile(p, create, createNew, truncate)) {
            throw FilesRt.missing(p);
        }
        boolean sync = options.contains(StandardOpenOption.SYNC) || options.contains(StandardOpenOption.DSYNC);
        OpenFile file = FilesRt.opened(p);
        if (options.contains(StandardOpenOption.DELETE_ON_CLOSE)) {
            FilesRt.deletePath(p);
        }
        return new FileChannel(read, write, append, sync, file);
    }

    /** Every operation's first check: open, and (as an interruptible channel) not entered with the interrupt status set. */
    private void checkOpen() throws IOException {
        if (closed()) {
            throw new ClosedChannelException();
        }
        nz.rd.determino.internal.sandbox.SocketsRt.interruptibly(
                this, () -> null); // Set: closes this, ClosedByInterruptException.
    }

    private interface Io<T> {
        T run() throws IOException;
    }

    /** {@code io}; if the file was closed before it, as a channel says so. */
    private <T> T on(Io<T> io) throws IOException {
        try {
            return io.run();
        } catch (java.nio.channels.ClosedByInterruptException e) {
            throw e;
        } catch (IOException e) {
            if (closed()) {
                throw new ClosedChannelException();
            }
            throw e;
        }
    }

    /** Whether it was closed before an operation ({@link FilesRt#closed}). */
    boolean closed() {
        return FilesRt.closed(file);
    }

    private void checkRead() throws IOException {
        checkOpen();
        if (!readable) {
            throw new NonReadableChannelException();
        }
    }

    private void checkWrite() throws IOException {
        checkOpen();
        if (!writable) {
            throw new NonWritableChannelException();
        }
    }

    private int readAt(ByteBuffer dst, long at) throws IOException {
        byte[] b = new byte[dst.remaining()];
        int n = b.length == 0 ? 0 : on(() -> FilesRt.read(file, at, b, 0, b.length));
        if (n > 0) {
            JdkCallsRt.copyUsesBuffer(dst, n, true);
            dst.put(b, 0, n);
        }
        return n;
    }

    private int writeAt(ByteBuffer src, long at) throws IOException {
        byte[] b = new byte[src.remaining()];
        JdkCallsRt.copyUsesBuffer(src, b.length, false);
        src.get(b);
        if (b.length > 0) {
            on(() -> {
                FilesRt.writeAt(file, at, b, 0, b.length);
                return null;
            });
            synced();
        }
        return b.length;
    }

    private void synced() throws IOException {
        if (syncEachWrite) {
            on(() -> {
                FilesRt.sync(file);
                return null;
            });
        }
    }

    @Override
    public int read(ByteBuffer dst) throws IOException {
        return (int) read(new ByteBuffer[] {dst}, 0, 1);
    }

    public int read(ByteBuffer dst, long at) throws IOException {
        if (at < 0) {
            throw new IllegalArgumentException("Negative position");
        }
        checkRead();
        Buffers.checkWritable(new ByteBuffer[] {dst}, 0, 1);
        return readAt(dst, at);
    }

    /** One read of the file, at the position, into the buffers in turn. */
    @Override
    public long read(ByteBuffer[] dsts, int offset, int length) throws IOException {
        java.util.Objects.checkFromIndexSize(offset, length, dsts.length);
        checkRead();
        Buffers.checkWritable(dsts, offset, length);
        byte[] b = new byte[Buffers.remaining(dsts, offset, length)];
        int n = b.length == 0 ? 0 : on(() -> FilesRt.read(file, b, 0, b.length));
        Buffers.scatter(b, n, dsts, offset, length);
        return n;
    }

    @Override
    public long read(ByteBuffer[] dsts) throws IOException {
        return read(dsts, 0, dsts.length);
    }

    @Override
    public int write(ByteBuffer src) throws IOException {
        return (int) write(new ByteBuffer[] {src}, 0, 1);
    }

    public int write(ByteBuffer src, long at) throws IOException {
        if (at < 0) {
            throw new IllegalArgumentException("Negative position");
        }
        checkWrite();
        return writeAt(src, at);
    }

    /** One write to the file, at the position or (appending) its end, of what the buffers hold in turn. */
    @Override
    public long write(ByteBuffer[] srcs, int offset, int length) throws IOException {
        java.util.Objects.checkFromIndexSize(offset, length, srcs.length);
        checkWrite();
        byte[] b = Buffers.gather(srcs, offset, length);
        if (b.length == 0) {
            return 0;
        }
        if (append) {
            on(() -> {
                FilesRt.write(file, b, 0, b.length);
                return null;
            });
        } else {
            on(() -> {
                FilesRt.writeAt(file, b, 0, b.length);
                return null;
            });
        }
        synced();
        return b.length;
    }

    @Override
    public long write(ByteBuffer[] srcs) throws IOException {
        return write(srcs, 0, srcs.length);
    }

    @Override
    public long position() throws IOException {
        checkOpen();
        return on(() -> append ? FilesRt.size(file) : FilesRt.at(file));
    }

    @Override
    public FileChannel position(long newPosition) throws IOException {
        if (newPosition < 0) {
            throw new IllegalArgumentException();
        }
        checkOpen();
        on(() -> {
            FilesRt.seek(file, newPosition);
            return null;
        });
        return this;
    }

    @Override
    public long size() throws IOException {
        checkOpen();
        return on(() -> FilesRt.size(file));
    }

    @Override
    public FileChannel truncate(long size) throws IOException {
        if (size < 0) {
            throw new IllegalArgumentException("Negative size");
        }
        checkWrite();
        on(() -> {
            FilesRt.truncate(file, size);
            return null;
        });
        return this;
    }

    /** fsync, whether or not {@code metaData}: what the file holds reaches the disk. */
    public void force(boolean metaData) throws IOException {
        checkOpen();
        on(() -> {
            FilesRt.sync(file);
            return null;
        });
    }

    public long transferTo(long at, long count, WritableByteChannel target) throws IOException {
        checkRead();
        checkTransfer(at, count);
        long size = on(() -> FilesRt.size(file));
        if (at >= size) {
            return 0;
        }
        ByteBuffer b = ByteBuffer.allocate((int) Math.min(count, Math.min(size - at, 1 << 20)));
        int n = readAt(b, at);
        if (n <= 0) {
            return 0;
        }
        b.flip();
        return target.write(b);
    }

    private static void checkTransfer(long at, long count) {
        if (at < 0 || count < 0) {
            throw new IllegalArgumentException();
        }
    }

    public long transferFrom(ReadableByteChannel src, long at, long count) throws IOException {
        checkWrite();
        checkTransfer(at, count);
        if (at > on(() -> FilesRt.size(file))) {
            return 0;
        }
        ByteBuffer b = ByteBuffer.allocate((int) Math.min(count, 1 << 20));
        int n = src.read(b);
        if (n <= 0) {
            return 0;
        }
        b.flip();
        return writeAt(b, at);
    }

    /** A mapping of the file: see {@code Disks.map}. Its view's reads and writes are memory, not steps. */
    public MappedByteBuffer map(MapMode mode, long at, long size) throws IOException {
        checkOpen();
        if (mode == null) {
            throw new NullPointerException("Mode is null");
        }
        if (!readable) {
            throw new NonReadableChannelException();
        }
        if (mode != MapMode.READ_ONLY && !writable) {
            throw new NonWritableChannelException();
        }
        return on(() -> FilesRt.map(file, mode.toString(), at, size));
    }

    public FileLock lock() throws IOException {
        return lock(0L, Long.MAX_VALUE, false);
    }

    /**
     * Waits for the lock. Interruptible, as the JDK's: begun with the interrupt status set, or interrupted while it
     * waits, the channel closes and it throws {@code FileLockInterruptionException}, the status still set.
     */
    public FileLock lock(long at, long size, boolean shared) throws IOException {
        if (closed()) {
            throw new ClosedChannelException();
        }
        checkLock(shared);
        try {
            nz.rd.determino.internal.sandbox.SocketsRt.interruptibly(this, () -> on(() -> FilesRt.lock(file, true)));
        } catch (java.nio.channels.ClosedByInterruptException e) {
            throw new java.nio.channels.FileLockInterruptionException();
        }
        return held(at, size);
    }

    public FileLock tryLock() throws IOException {
        return tryLock(0L, Long.MAX_VALUE, false);
    }

    /** Never waits, so (as the JDK's) not interruptible: the interrupt status doesn't stop it. */
    public FileLock tryLock(long at, long size, boolean shared) throws IOException {
        if (closed()) {
            throw new ClosedChannelException();
        }
        checkLock(shared);
        return on(() -> FilesRt.lock(file, false)) ? held(at, size) : null;
    }

    /** The asynchronous channel this one is under, or null. */
    AsynchronousFileChannel asynchronous;

    void checkReadable() {
        if (!readable) {
            throw new NonReadableChannelException();
        }
    }

    void checkWritable() {
        if (!writable) {
            throw new NonWritableChannelException();
        }
    }

    /** Throws {@code OverlappingFileLockException} if this process holds the file's lock. */
    void checkOverlap() {
        FilesRt.checkOverlap(file);
    }

    void checkLock(boolean shared) {
        if (shared && !readable) {
            throw new NonReadableChannelException();
        }
        if (!shared && !writable) {
            throw new NonWritableChannelException();
        }
    }

    private FileLock held(long at, long size) {
        FileLock l = new FileLock(this, asynchronous, at, size);
        locks.add(l);
        return l;
    }

    void released(FileLock l) {
        if (locks.remove(l)) {
            FilesRt.unlock(file);
        }
    }

    @Override
    public boolean isOpen() {
        return file == null ? !ownClosed : FilesRt.isOpen(file);
    }

    /** A program's own channel's part of its close, called once. */
    protected void implCloseChannel() throws IOException {}

    /** Before an operation of a program's own channel that may wait: entered with the interrupt status set, it closes. */
    protected final void begin() {
        try {
            nz.rd.determino.internal.sandbox.SocketsRt.interruptibly(this, () -> null);
        } catch (IOException e) {
            // Closed: end says so.
        }
    }

    /** After it. */
    protected final void end(boolean completed) throws java.nio.channels.AsynchronousCloseException {
        try {
            nz.rd.determino.internal.sandbox.SocketsRt.interruptibly(this, () -> null);
        } catch (java.nio.channels.ClosedByInterruptException e) {
            throw e;
        } catch (IOException e) {
            // Its own close failed: as the JDK, which ignores that.
        }
        if (!completed && !isOpen()) {
            throw new java.nio.channels.AsynchronousCloseException();
        }
    }

    @Override
    public void close() throws IOException {
        if (file == null) {
            synchronized (closeLock) {
                if (!ownClosed) {
                    ownClosed = true;
                    implCloseChannel();
                }
            }
            return;
        }
        shut();
    }

    /** Closes the file, for a stream of its too; false if it was closed. */
    public boolean shut() {
        if (!FilesRt.close(file)) {
            return false;
        }
        for (FileLock l : List.copyOf(locks)) {
            released(l);
        }
        return true;
    }

    /** As the JDK's: the modes {@code map} takes (which ends the run). */
    public static class MapMode {
        public static final MapMode READ_ONLY = new MapMode("READ_ONLY");
        public static final MapMode READ_WRITE = new MapMode("READ_WRITE");
        public static final MapMode PRIVATE = new MapMode("PRIVATE");
        private final String name;

        private MapMode(String name) {
            this.name = name;
        }

        @Override
        public String toString() {
            return name;
        }
    }
}
