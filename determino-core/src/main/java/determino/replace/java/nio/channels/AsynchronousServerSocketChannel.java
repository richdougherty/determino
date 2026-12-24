package determino.replace.java.nio.channels;

import java.io.IOException;
import java.net.SocketAddress;
import java.net.SocketOption;
import java.nio.channels.AsynchronousCloseException;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.CompletionHandler;
import java.util.Set;
import java.util.concurrent.Future;
import nz.rd.determino.internal.sandbox.SocketsRt;

/**
 * The guest's {@code java.nio.channels.AsynchronousServerSocketChannel} in the sandbox: a sandbox
 * {@code ServerSocketChannel}, non-blocking, whose accepts wait on a thread of the run's (see
 * {@link AsynchronousSocketChannel}). Written as a program is.
 */
public class AsynchronousServerSocketChannel
        implements java.nio.channels.AsynchronousChannel, java.nio.channels.NetworkChannel {
    private final AsynchronousChannelGroup group;
    private final ServerSocketChannel ch;
    private boolean accepting;
    /** An accept was cancelled: no more of them. */
    private boolean acceptKilled;

    private boolean open = true;

    private AsynchronousServerSocketChannel(AsynchronousChannelGroup group) throws IOException {
        this.group = AsynchronousChannelGroup.orDefault(group);
        this.group.opened(this);
        this.ch = ServerSocketChannel.open();
        ch.configureBlocking(false);
    }

    protected AsynchronousServerSocketChannel(java.nio.channels.spi.AsynchronousChannelProvider provider)
            throws IOException {
        this((AsynchronousChannelGroup) null);
    }

    public static AsynchronousServerSocketChannel open(AsynchronousChannelGroup group) throws IOException {
        return new AsynchronousServerSocketChannel(group);
    }

    public static AsynchronousServerSocketChannel open() throws IOException {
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
        ch.close(); // Wakes a pending accept: it fails with AsynchronousCloseException.
        group.closed(this);
    }

    private synchronized void killAccept() {
        acceptKilled = true;
    }

    private void checkOpen() throws ClosedChannelException {
        if (!isOpen()) {
            throw new ClosedChannelException();
        }
    }

    @Override
    public final AsynchronousServerSocketChannel bind(SocketAddress local) throws IOException {
        return bind(local, 0);
    }

    public AsynchronousServerSocketChannel bind(SocketAddress local, int backlog) throws IOException {
        checkOpen();
        ch.bind(local, backlog);
        return this;
    }

    @Override
    public <T> AsynchronousServerSocketChannel setOption(SocketOption<T> name, T value) throws IOException {
        checkOpen();
        ch.setOption(name, value);
        return this;
    }

    @Override
    public <T> T getOption(SocketOption<T> name) throws IOException {
        checkOpen();
        return ch.getOption(name);
    }

    @Override
    public Set<SocketOption<?>> supportedOptions() {
        return ch.supportedOptions();
    }

    @Override
    public SocketAddress getLocalAddress() throws IOException {
        checkOpen();
        return ch.getLocalAddress();
    }

    public <A> void accept(A attachment, CompletionHandler<AsynchronousSocketChannel, ? super A> handler) {
        java.util.Objects.requireNonNull(handler, "'handler' is null");
        accept(new AsynchronousOps.Pending<>(attachment, handler, this::close, this::killAccept));
    }

    public Future<AsynchronousSocketChannel> accept() {
        AsynchronousOps.Pending<AsynchronousSocketChannel, Object> p =
                new AsynchronousOps.Pending<>(null, null, this::close, this::killAccept);
        accept(p);
        return p;
    }

    private <A> void accept(AsynchronousOps.Pending<AsynchronousSocketChannel, A> p) {
        synchronized (this) {
            if (open) {
                if (ch.listenerId() < 0) {
                    throw new java.nio.channels.NotYetBoundException();
                }
                if (acceptKilled) {
                    throw new RuntimeException("Accept not allowed due to cancellation");
                }
                if (accepting) {
                    throw new java.nio.channels.AcceptPendingException();
                }
                accepting = true;
            }
        }
        if (!isOpen()) {
            AsynchronousOps.start(
                    group,
                    p,
                    () -> {
                        throw new ClosedChannelException();
                    },
                    () -> {});
            return;
        }
        int id = ch.listenerId();
        AsynchronousOps.start(
                group,
                p,
                () -> {
                    for (; ; ) {
                        SocketChannel c;
                        try {
                            c = ch.accept();
                        } catch (ClosedChannelException e) {
                            throw new AsynchronousCloseException();
                        }
                        if (c != null) {
                            return new AsynchronousSocketChannel(group, c);
                        }
                        SocketsRt.awaitReady(id, SelectionKey.OP_ACCEPT, 0, "accept of " + ch.getLocalAddress());
                    }
                },
                () -> {
                    synchronized (this) {
                        accepting = false;
                    }
                });
    }

    @Override
    public String toString() {
        return "AsynchronousServerSocketChannel[" + ch + "]";
    }
}
