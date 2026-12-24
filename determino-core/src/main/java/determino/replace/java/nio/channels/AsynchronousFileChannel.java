package determino.replace.java.nio.channels;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.CompletionHandler;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.attribute.FileAttribute;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

/**
 * The guest's {@code java.nio.channels.AsynchronousFileChannel} in the sandbox: a sandbox {@code FileChannel} on the
 * run's disk, each operation on a thread of the run's (or the executor's it was opened with), which then completes its
 * future and calls its handler. Operations may overlap, and complete in any order. A lock is the {@code FileChannel}'s
 * ({@code acquiredBy()} is that channel). Written as a program is.
 */
public class AsynchronousFileChannel implements java.nio.channels.AsynchronousChannel {
    private final FileChannel ch;
    private final ExecutorService executor;
    private final AsynchronousChannelGroup group;

    /** For a program's own subclass, which overrides all that uses these (Jimfs's files in memory). */
    protected AsynchronousFileChannel() {
        this.ch = null;
        this.executor = null;
        this.group = null;
    }

    private AsynchronousFileChannel(FileChannel ch, ExecutorService executor) throws IOException {
        this.ch = ch;
        ch.asynchronous = this;
        this.executor = executor;
        this.group = AsynchronousChannelGroup.orDefault(null);
    }

    public static AsynchronousFileChannel open(
            Path file, Set<? extends OpenOption> options, ExecutorService executor, FileAttribute<?>... attrs)
            throws IOException {
        return new AsynchronousFileChannel(FileChannel.open(file, options, attrs), executor);
    }

    public static AsynchronousFileChannel open(Path file, OpenOption... options) throws IOException {
        return new AsynchronousFileChannel(FileChannel.open(file, options), null);
    }

    @Override
    public boolean isOpen() {
        return ch.isOpen();
    }

    @Override
    public void close() throws IOException {
        ch.close();
    }

    public long size() throws IOException {
        return ch.size();
    }

    public AsynchronousFileChannel truncate(long size) throws IOException {
        ch.truncate(size);
        return this;
    }

    public void force(boolean metaData) throws IOException {
        ch.force(metaData);
    }

    private <V, A> AsynchronousOps.Pending<V, A> start(
            A attachment, CompletionHandler<V, ? super A> handler, AsynchronousOps.Io<V> io) {
        AsynchronousOps.Pending<V, A> p = new AsynchronousOps.Pending<>(attachment, handler, this::close);
        if (ch.closed()) {
            AsynchronousOps.start(
                    group,
                    p,
                    () -> {
                        throw new ClosedChannelException();
                    },
                    () -> {});
        } else if (executor != null) {
            executor.execute(() -> {
                V v = null;
                Throwable failure = null;
                try {
                    v = io.run();
                } catch (Throwable e) {
                    failure = e;
                }
                p.finish(v, failure);
            });
        } else {
            AsynchronousOps.start(group, p, io, () -> {});
        }
        return p;
    }

    private static long position(long position) {
        if (position < 0) {
            throw new IllegalArgumentException("Negative position");
        }
        return position;
    }

    public <A> void read(ByteBuffer dst, long position, A attachment, CompletionHandler<Integer, ? super A> handler) {
        java.util.Objects.requireNonNull(handler, "'handler' is null");
        read(dst, position, attachment, handler, true);
    }

    public Future<Integer> read(ByteBuffer dst, long position) {
        return read(dst, position, null, null, true);
    }

    private <A> Future<Integer> read(
            ByteBuffer dst,
            long position,
            A attachment,
            CompletionHandler<Integer, ? super A> handler,
            boolean unused) {
        long at = position(position);
        ch.checkReadable();
        if (dst.isReadOnly()) {
            throw new IllegalArgumentException("Read-only buffer");
        }
        return start(attachment, handler, () -> ch.read(dst, at));
    }

    public <A> void write(ByteBuffer src, long position, A attachment, CompletionHandler<Integer, ? super A> handler) {
        java.util.Objects.requireNonNull(handler, "'handler' is null");
        write(src, position, attachment, handler, true);
    }

    public Future<Integer> write(ByteBuffer src, long position) {
        return write(src, position, null, null, true);
    }

    private <A> Future<Integer> write(
            ByteBuffer src,
            long position,
            A attachment,
            CompletionHandler<Integer, ? super A> handler,
            boolean unused) {
        long at = position(position);
        ch.checkWritable();
        return start(attachment, handler, () -> ch.write(src, at));
    }

    public <A> void lock(
            long position, long size, boolean shared, A attachment, CompletionHandler<FileLock, ? super A> handler) {
        java.util.Objects.requireNonNull(handler, "'handler' is null");
        startLock(position, size, shared, attachment, handler);
    }

    /** Refused at once if the process holds one that overlaps it: only the wait for another's is the operation. */
    private <A> Future<FileLock> startLock(
            long position, long size, boolean shared, A attachment, CompletionHandler<FileLock, ? super A> handler) {
        ch.checkLock(shared);
        if (!ch.closed()) {
            ch.checkOverlap();
        }
        return start(attachment, handler, () -> ch.lock(position, size, shared));
    }

    public final <A> void lock(A attachment, CompletionHandler<FileLock, ? super A> handler) {
        lock(0L, Long.MAX_VALUE, false, attachment, handler);
    }

    public Future<FileLock> lock(long position, long size, boolean shared) {
        return startLock(position, size, shared, null, null);
    }

    public final Future<FileLock> lock() {
        return lock(0L, Long.MAX_VALUE, false);
    }

    public FileLock tryLock(long position, long size, boolean shared) throws IOException {
        return ch.tryLock(position, size, shared);
    }

    public final FileLock tryLock() throws IOException {
        return tryLock(0L, Long.MAX_VALUE, false);
    }

    @Override
    public String toString() {
        return "AsynchronousFileChannel[" + ch + "]";
    }
}
