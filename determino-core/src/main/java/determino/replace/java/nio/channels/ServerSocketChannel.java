package determino.replace.java.nio.channels;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.SocketOption;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.NotYetBoundException;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import nz.rd.determino.internal.sandbox.SocketsRt;

/** The guest's {@code java.nio.channels.ServerSocketChannel} in the sandbox: a listener the machine keeps. */
public class ServerSocketChannel extends determino.replace.java.nio.channels.spi.AbstractSelectableChannel
        implements java.nio.channels.NetworkChannel {
    private int id = -1;
    private final Map<SocketOption<?>, Object> options = new HashMap<>();

    protected ServerSocketChannel() {}

    public static ServerSocketChannel open() throws IOException {
        return new ServerSocketChannel();
    }

    @Override
    public final int validOps() {
        return SelectionKey.OP_ACCEPT;
    }

    @Override
    protected int readyOps() {
        return !open ? validOps() : id >= 0 && SocketsRt.acceptable(id) ? SelectionKey.OP_ACCEPT : 0;
    }

    @Override
    public ServerSocketChannel bind(SocketAddress local) throws IOException {
        return bind(local, 0);
    }

    public ServerSocketChannel bind(SocketAddress local, int backlog) throws IOException {
        if ($determino$closed()) {
            throw new ClosedChannelException();
        }
        if (id >= 0) {
            throw new java.nio.channels.AlreadyBoundException();
        }
        if (local != null && !(local instanceof InetSocketAddress)) {
            throw new java.nio.channels.UnsupportedAddressTypeException();
        }
        InetSocketAddress a = local == null ? new InetSocketAddress(0) : (InetSocketAddress) local;
        id = SocketsRt.listen(
                this, a.getAddress() == null ? a.getHostString() : SocketsRt.hostOf(a.getAddress()), a.getPort());
        return this;
    }

    public SocketChannel accept() throws IOException {
        if ($determino$closed()) {
            throw new ClosedChannelException();
        }
        if (id < 0) {
            throw new NotYetBoundException();
        }
        int c = blocking ? SocketsRt.interruptibly(this, () -> SocketsRt.accept(id, 0)) : SocketsRt.acceptNow(id);
        return c < 0 ? null : new SocketChannel(c);
    }

    private determino.replace.java.net.ServerSocket socket;

    public determino.replace.java.net.ServerSocket socket() {
        if (socket == null) {
            socket = determino.replace.java.net.ServerSocket.ofChannel(this);
        }
        return socket;
    }

    /** The machine's listener for this channel, or -1 while it is unbound (for {@link #socket()}'s view). */
    public int listenerId() {
        return id;
    }

    @Override
    public SocketAddress getLocalAddress() throws IOException {
        SocketsRt.asks(this);
        return id < 0
                ? null
                : new InetSocketAddress(SocketsRt.known(SocketsRt.listenerHost(id)), SocketsRt.listenerPort(id));
    }

    @Override
    public <T> ServerSocketChannel setOption(SocketOption<T> name, T value) throws IOException {
        $determino$option(true);
        if ($determino$closed()) {
            throw new ClosedChannelException();
        }
        nz.rd.determino.internal.sandbox.ChannelOptions.check(supportedOptions(), name, value);
        options.put(name, value);
        return this;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T getOption(SocketOption<T> name) throws IOException {
        $determino$option(false);
        if ($determino$closed()) {
            throw new ClosedChannelException();
        }
        nz.rd.determino.internal.sandbox.ChannelOptions.supported(supportedOptions(), name);
        return (T) options.getOrDefault(name, nz.rd.determino.internal.sandbox.ChannelOptions.defaultOf(true, name));
    }

    @Override
    public Set<SocketOption<?>> supportedOptions() {
        return nz.rd.determino.internal.sandbox.ChannelOptions.SERVER;
    }

    @Override
    protected void $determino$option(boolean sets) {
        if (id >= 0) {
            SocketsRt.listenerOption(this, id, sets);
        } else if (sets) {
            SocketsRt.sets(this);
        } else {
            SocketsRt.asks(this);
        }
    }

    @Override
    protected void implClose() throws IOException {
        if (id >= 0) {
            SocketsRt.closeListener(this, id);
        } else {
            SocketsRt.sets(this);
        }
    }

    @Override
    public String toString() {
        return "ServerSocketChannel[" + (id < 0 ? "unbound" : "listening " + id) + (open ? "" : " closed") + "]";
    }
}
