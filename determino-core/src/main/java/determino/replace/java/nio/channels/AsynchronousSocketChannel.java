package determino.replace.java.nio.channels;

import java.io.IOException;
import java.net.SocketAddress;
import java.net.SocketOption;
import java.nio.ByteBuffer;
import java.nio.channels.AsynchronousCloseException;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.CompletionHandler;
import java.nio.channels.NotYetConnectedException;
import java.util.Set;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import nz.rd.determino.internal.sandbox.SocketsRt;

/**
 * The guest's {@code java.nio.channels.AsynchronousSocketChannel} in the sandbox, over the machine's connections: a
 * sandbox {@code SocketChannel}, non-blocking. Each operation waits for the connection on a thread of the run's, as
 * the JDK's poller does, then does what a non-blocking read or write does, so it may complete with less than asked
 * (a read with what has arrived or less, a write with what the connection took). Then its future completes and its
 * handler runs, where the channel's group runs handlers. Written as a program is.
 */
public class AsynchronousSocketChannel
        implements java.nio.channels.AsynchronousByteChannel, java.nio.channels.NetworkChannel {
    private final AsynchronousChannelGroup group;
    private final SocketChannel ch;
    private final String name;
    private boolean connecting;
    private boolean reading;
    private boolean writing;
    /** No more of an operation that ran out of time or was cancelled: how much of it was done isn't known. */
    private boolean readKilled;

    private boolean writeKilled;
    private boolean open = true;

    private static int count;

    AsynchronousSocketChannel(AsynchronousChannelGroup group, SocketChannel ch) throws IOException {
        this.group = AsynchronousChannelGroup.orDefault(group);
        this.group.opened(this);
        this.ch = ch;
        ch.configureBlocking(false);
        this.name = "async channel " + count++;
    }

    protected AsynchronousSocketChannel(java.nio.channels.spi.AsynchronousChannelProvider provider) throws IOException {
        this(null, SocketChannel.open());
    }

    public static AsynchronousSocketChannel open(AsynchronousChannelGroup group) throws IOException {
        return new AsynchronousSocketChannel(group, SocketChannel.open());
    }

    public static AsynchronousSocketChannel open() throws IOException {
        return open(null);
    }

    /** Not modelled: the sandbox's channels have no provider. */
    public final java.nio.channels.spi.AsynchronousChannelProvider provider() {
        return null;
    }

    @Override
    public synchronized boolean isOpen() {
        return open;
    }

    @Override
    public void close() throws IOException {
        synchronized (this) {
            if (!open) {
                return;
            }
            open = false;
        }
        ch.close(); // Wakes an operation waiting on the connection: it fails with AsynchronousCloseException.
        group.closed(this);
    }

    private void checkOpen() throws ClosedChannelException {
        if (!isOpen()) {
            throw new ClosedChannelException();
        }
    }

    @Override
    public AsynchronousSocketChannel bind(SocketAddress local) throws IOException {
        checkOpen();
        ch.bind(local);
        return this;
    }

    @Override
    public <T> AsynchronousSocketChannel setOption(SocketOption<T> option, T value) throws IOException {
        checkOpen();
        ch.setOption(option, value);
        return this;
    }

    @Override
    public <T> T getOption(SocketOption<T> option) throws IOException {
        checkOpen();
        return ch.getOption(option);
    }

    @Override
    public Set<SocketOption<?>> supportedOptions() {
        return ch.supportedOptions();
    }

    public AsynchronousSocketChannel shutdownInput() throws IOException {
        checkOpen();
        ch.shutdownInput();
        return this;
    }

    public AsynchronousSocketChannel shutdownOutput() throws IOException {
        checkOpen();
        ch.shutdownOutput();
        return this;
    }

    public SocketAddress getRemoteAddress() throws IOException {
        checkOpen();
        return ch.getRemoteAddress();
    }

    @Override
    public SocketAddress getLocalAddress() throws IOException {
        checkOpen();
        return ch.getLocalAddress();
    }

    private static IllegalStateException killed(String what) {
        return new IllegalStateException(what + " not allowed due to timeout or cancellation");
    }

    /** A cancelled connect may have connected: no reads or writes of it. */
    private synchronized void killConnect() {
        readKilled = true;
        writeKilled = true;
    }

    private synchronized void killRead() {
        readKilled = true;
    }

    private synchronized void killWrite() {
        writeKilled = true;
    }

    // ---- connect ----

    public <A> void connect(SocketAddress remote, A attachment, CompletionHandler<Void, ? super A> handler) {
        java.util.Objects.requireNonNull(handler, "'handler' is null");
        connect(remote, new AsynchronousOps.Pending<>(attachment, handler, this::close, this::killConnect));
    }

    public Future<Void> connect(SocketAddress remote) {
        AsynchronousOps.Pending<Void, Object> p =
                new AsynchronousOps.Pending<>(null, null, this::close, this::killConnect);
        connect(remote, p);
        return p;
    }

    private <A> void connect(SocketAddress remote, AsynchronousOps.Pending<Void, A> p) {
        java.util.Objects.requireNonNull(remote, "'remote' is null");
        synchronized (this) {
            if (!open) {
                AsynchronousOps.start(
                        group,
                        p,
                        () -> {
                            throw new ClosedChannelException();
                        },
                        () -> {});
                return;
            }
            if (remote instanceof java.net.InetSocketAddress a && a.isUnresolved()) {
                throw new java.nio.channels.UnresolvedAddressException();
            }
            if (ch.isConnected()) {
                throw new java.nio.channels.AlreadyConnectedException();
            }
            if (connecting) {
                throw new java.nio.channels.ConnectionPendingException();
            }
            connecting = true;
        }
        AsynchronousOps.start(
                group,
                p,
                () -> {
                    try {
                        ch.connect(remote);
                    } catch (ClosedChannelException e) {
                        throw new AsynchronousCloseException();
                    } catch (IOException e) {
                        close(); // A connect that fails closes the channel, as the JDK's does.
                        throw e;
                    }
                    return null;
                },
                () -> {
                    synchronized (this) {
                        connecting = false;
                    }
                });
    }

    // ---- read ----

    public <A> void read(
            ByteBuffer dst, long timeout, TimeUnit unit, A attachment, CompletionHandler<Integer, ? super A> handler) {
        java.util.Objects.requireNonNull(handler, "'handler' is null");
        read(
                new ByteBuffer[] {dst},
                0,
                1,
                timeout,
                unit,
                new AsynchronousOps.Pending<Integer, A>(attachment, handler, this::close, this::killRead),
                true);
    }

    public final <A> void read(ByteBuffer dst, A attachment, CompletionHandler<Integer, ? super A> handler) {
        read(dst, 0L, TimeUnit.MILLISECONDS, attachment, handler);
    }

    @Override
    public Future<Integer> read(ByteBuffer dst) {
        AsynchronousOps.Pending<Integer, Object> p =
                new AsynchronousOps.Pending<>(null, null, this::close, this::killRead);
        read(new ByteBuffer[] {dst}, 0, 1, 0L, TimeUnit.MILLISECONDS, p, true);
        return p;
    }

    public <A> void read(
            ByteBuffer[] dsts,
            int offset,
            int length,
            long timeout,
            TimeUnit unit,
            A attachment,
            CompletionHandler<Long, ? super A> handler) {
        java.util.Objects.requireNonNull(handler, "'handler' is null");
        java.util.Objects.checkFromIndexSize(offset, length, dsts.length);
        read(
                dsts,
                offset,
                length,
                timeout,
                unit,
                new AsynchronousOps.Pending<Long, A>(attachment, handler, this::close, this::killRead),
                false);
    }

    @SuppressWarnings("unchecked")
    private <V, A> void read(
            ByteBuffer[] dsts,
            int offset,
            int length,
            long timeout,
            TimeUnit unit,
            AsynchronousOps.Pending<V, A> p,
            boolean one) {
        for (int i = offset; i < offset + length; i++) {
            if (dsts[i].isReadOnly()) {
                throw new IllegalArgumentException("Read-only buffer");
            }
        }
        if (!begin(true, p)) {
            return;
        }
        long deadline = AsynchronousOps.deadline(timeout, unit);
        int id = SocketChannel.$determino$connection(ch);
        AsynchronousOps.start(
                group,
                p,
                () -> {
                    boolean room = false;
                    for (int i = offset; i < offset + length; i++) {
                        room |= dsts[i].hasRemaining();
                    }
                    if (!room) {
                        return (V) (one ? (Object) 0 : (Object) 0L);
                    }
                    for (; ; ) {
                        long n;
                        try {
                            n = one ? ch.read(dsts[offset]) : ch.read(dsts, offset, length);
                        } catch (ClosedChannelException e) {
                            throw isOpen() ? e : new AsynchronousCloseException(); // Closed while it waited.
                        }
                        if (n != 0) {
                            return (V) (one ? (Object) (int) n : (Object) n);
                        }
                        long left;
                        try {
                            left = AsynchronousOps.waitMillis(deadline);
                        } catch (java.nio.channels.InterruptedByTimeoutException e) {
                            killRead();
                            throw e;
                        }
                        SocketsRt.awaitReady(id, SelectionKey.OP_READ, left, "read of " + name);
                    }
                },
                () -> {
                    synchronized (this) {
                        reading = false;
                    }
                });
    }

    /** Marks a read (or write) pending; false if the channel is closed, {@code p} then failing as the JDK's does. */
    private boolean begin(boolean read, AsynchronousOps.Pending<?, ?> p) {
        synchronized (this) {
            if (open) {
                if (!ch.isConnected()) {
                    throw new NotYetConnectedException();
                }
                if (read ? readKilled : writeKilled) {
                    throw killed(read ? "Reading" : "Writing");
                }
                if (read ? reading : writing) {
                    throw read
                            ? new java.nio.channels.ReadPendingException()
                            : new java.nio.channels.WritePendingException();
                }
                if (read) {
                    reading = true;
                } else {
                    writing = true;
                }
                return true;
            }
        }
        AsynchronousOps.start(
                group,
                p,
                () -> {
                    throw new ClosedChannelException();
                },
                () -> {});
        return false;
    }

    // ---- write ----

    public <A> void write(
            ByteBuffer src, long timeout, TimeUnit unit, A attachment, CompletionHandler<Integer, ? super A> handler) {
        java.util.Objects.requireNonNull(handler, "'handler' is null");
        write(
                new ByteBuffer[] {src},
                0,
                1,
                timeout,
                unit,
                new AsynchronousOps.Pending<Integer, A>(attachment, handler, this::close, this::killWrite),
                true);
    }

    public final <A> void write(ByteBuffer src, A attachment, CompletionHandler<Integer, ? super A> handler) {
        write(src, 0L, TimeUnit.MILLISECONDS, attachment, handler);
    }

    @Override
    public Future<Integer> write(ByteBuffer src) {
        AsynchronousOps.Pending<Integer, Object> p =
                new AsynchronousOps.Pending<>(null, null, this::close, this::killWrite);
        write(new ByteBuffer[] {src}, 0, 1, 0L, TimeUnit.MILLISECONDS, p, true);
        return p;
    }

    public <A> void write(
            ByteBuffer[] srcs,
            int offset,
            int length,
            long timeout,
            TimeUnit unit,
            A attachment,
            CompletionHandler<Long, ? super A> handler) {
        java.util.Objects.requireNonNull(handler, "'handler' is null");
        java.util.Objects.checkFromIndexSize(offset, length, srcs.length);
        write(
                srcs,
                offset,
                length,
                timeout,
                unit,
                new AsynchronousOps.Pending<Long, A>(attachment, handler, this::close, this::killWrite),
                false);
    }

    @SuppressWarnings("unchecked")
    private <V, A> void write(
            ByteBuffer[] srcs,
            int offset,
            int length,
            long timeout,
            TimeUnit unit,
            AsynchronousOps.Pending<V, A> p,
            boolean one) {
        if (!begin(false, p)) {
            return;
        }
        long deadline = AsynchronousOps.deadline(timeout, unit);
        int id = SocketChannel.$determino$connection(ch);
        AsynchronousOps.start(
                group,
                p,
                () -> {
                    boolean any = false;
                    for (int i = offset; i < offset + length; i++) {
                        any |= srcs[i].hasRemaining();
                    }
                    if (!any) {
                        return (V) (one ? (Object) 0 : (Object) 0L);
                    }
                    for (; ; ) {
                        long n;
                        try {
                            n = one ? ch.write(srcs[offset]) : ch.write(srcs, offset, length);
                        } catch (ClosedChannelException e) {
                            throw isOpen() ? e : new AsynchronousCloseException(); // Closed while it waited.
                        }
                        if (n != 0) {
                            return (V)
                                    (one
                                            ? (Object) (int) n
                                            : (Object) n); // What the connection took: perhaps less than all.
                        }
                        long left;
                        try {
                            left = AsynchronousOps.waitMillis(deadline);
                        } catch (java.nio.channels.InterruptedByTimeoutException e) {
                            killWrite();
                            throw e;
                        }
                        SocketsRt.awaitReady(id, SelectionKey.OP_WRITE, left, "write of " + name);
                    }
                },
                () -> {
                    synchronized (this) {
                        writing = false;
                    }
                });
    }

    @Override
    public String toString() {
        return "AsynchronousSocketChannel[" + ch + "]";
    }
}
