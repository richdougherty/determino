package determino.replace.java.nio.channels;

import java.io.IOException;
import java.nio.channels.ClosedChannelException;
import nz.rd.determino.internal.sandbox.SocketsRt;

/** The guest's {@code java.nio.channels.FileLock}: the whole file, exclusive, held by the process (see {@link FileChannel}). */
public class FileLock implements AutoCloseable {
    private final FileChannel channel;
    private final long position;
    private final long size;
    private boolean valid = true;
    /** The asynchronous channel it was taken through, whose {@code channel} is its own business; or null. */
    private final AsynchronousFileChannel asynchronous;
    /** Only of a program's own: a shared lock of a {@link FileChannel} here is taken as exclusive, as the JDK allows. */
    private final boolean shared;

    /** For a program's own subclass, which says what a release does and whether it is valid. */
    protected FileLock(FileChannel channel, long position, long size, boolean shared) {
        this(java.util.Objects.requireNonNull(channel, "Null channel"), null, position, size, shared);
        check(position, size);
    }

    /** As the other, through an asynchronous channel. */
    protected FileLock(AsynchronousFileChannel channel, long position, long size, boolean shared) {
        this(null, java.util.Objects.requireNonNull(channel, "Null channel"), position, size, shared);
        check(position, size);
    }

    private static void check(long position, long size) {
        if (position < 0) {
            throw new IllegalArgumentException("Negative position");
        }
        if (size < 0) {
            throw new IllegalArgumentException("Negative size");
        }
        if (position + size < 0) {
            throw new IllegalArgumentException("Position + size overflow");
        }
    }

    FileLock(FileChannel channel, AsynchronousFileChannel asynchronous, long position, long size) {
        this(channel, asynchronous, position, size, false);
    }

    private FileLock(
            FileChannel channel, AsynchronousFileChannel asynchronous, long position, long size, boolean shared) {
        this.shared = shared;
        this.channel = channel;
        this.asynchronous = asynchronous;
        this.position = position;
        this.size = size;
    }

    /** Null, as the JDK's, for a lock taken through an asynchronous channel. */
    public final FileChannel channel() {
        return asynchronous == null ? channel : null;
    }

    public java.nio.channels.Channel acquiredBy() {
        return asynchronous == null ? channel : asynchronous;
    }

    public final long position() {
        return position;
    }

    public final long size() {
        return size;
    }

    public final boolean isShared() {
        return shared;
    }

    public final boolean overlaps(long position, long size) {
        return position + size > this.position && this.position + this.size > position;
    }

    public boolean isValid() {
        SocketsRt.asks(this);
        return valid && channel.isOpen();
    }

    public void release() throws IOException {
        boolean open = channel.isOpen();
        SocketsRt.sets(this);
        if (valid) {
            valid = false;
            channel.released(this);
            if (!open) {
                throw new ClosedChannelException();
            }
        }
    }

    @Override
    public final void close() throws IOException {
        release();
    }

    @Override
    public final String toString() {
        return "FileLock[" + position + ":" + size + " " + (shared ? "shared" : "exclusive") + " "
                + (isValid() ? "valid" : "invalid") + "]";
    }
}
