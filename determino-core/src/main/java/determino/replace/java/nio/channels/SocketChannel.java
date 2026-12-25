package determino.replace.java.nio.channels;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.SocketOption;
import java.nio.ByteBuffer;
import java.nio.channels.AlreadyConnectedException;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.NotYetConnectedException;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import nz.rd.determino.internal.sandbox.SocketsRt;

/**
 * The guest's {@code java.nio.channels.SocketChannel} in the sandbox, over the machine's connections.
 * A connect completes at once (as the JDK allows for a local connection) or is refused; a non-blocking write may be
 * short.
 */
public class SocketChannel extends determino.replace.java.nio.channels.spi.AbstractSelectableChannel
        implements java.nio.channels.ByteChannel,
                java.nio.channels.ScatteringByteChannel,
                java.nio.channels.GatheringByteChannel,
                java.nio.channels.NetworkChannel {
    private int id = -1;
    private boolean inputShut;
    private boolean outputShut;
    private final Map<SocketOption<?>, Object> options = new HashMap<>();
    private determino.replace.java.net.Socket socket;

    protected SocketChannel() {}

    SocketChannel(int id) {
        this.id = id;
    }

    public static SocketChannel open() throws IOException {
        return new SocketChannel();
    }

    public static SocketChannel open(SocketAddress remote) throws IOException {
        SocketChannel c = new SocketChannel();
        c.connect(remote);
        return c;
    }

    @Override
    public final int validOps() {
        return SelectionKey.OP_READ | SelectionKey.OP_WRITE | SelectionKey.OP_CONNECT;
    }

    @Override
    protected int readyOps() {
        if (!open) {
            return validOps();
        }
        if (id < 0) {
            return 0;
        }
        return (SocketsRt.readable(id) ? SelectionKey.OP_READ : 0)
                | (SocketsRt.writable(id) ? SelectionKey.OP_WRITE : 0);
    }

    public boolean connect(SocketAddress remote) throws IOException {
        if ($determino$closed()) {
            throw new ClosedChannelException();
        }
        if (id >= 0) {
            throw new AlreadyConnectedException();
        }
        InetSocketAddress a = (InetSocketAddress) remote;
        String host = a.getAddress() != null ? SocketsRt.hostOf(a.getAddress()) : a.getHostString();
        if (a.isUnresolved() && SocketsRt.unresolvable(host)) {
            throw new java.nio.channels.UnresolvedAddressException();
        }
        try {
            id = blocking
                    ? SocketsRt.interruptibly(this, () -> SocketsRt.connect(this, host, a.getPort(), 0))
                    : SocketsRt.connect(this, host, a.getPort(), 0);
        } catch (IOException e) {
            // A connection that fails leaves the channel closed, as the JDK's connect does: nothing works on it
            // afterwards but isOpen, isConnectionPending and close.
            open = false;
            id = -1;
            throw e;
        }
        return true;
    }

    public boolean finishConnect() throws IOException {
        if ($determino$closed()) {
            throw new ClosedChannelException();
        }
        if (id < 0) {
            throw new java.nio.channels.NoConnectionPendingException();
        }
        return true;
    }

    public boolean isConnected() {
        SocketsRt.asks(this);
        return id >= 0 && open;
    }

    public boolean isConnectionPending() {
        return false;
    }

    private void checkConnected() throws IOException {
        if ($determino$closed()) {
            throw new ClosedChannelException();
        }
        if (id < 0) {
            throw new NotYetConnectedException();
        }
    }

    @Override
    public int read(ByteBuffer dst) throws IOException {
        return (int) read(new ByteBuffer[] {dst}, 0, 1);
    }

    /** One read of the connection, into the buffers in turn: it never waits for more once it has some. */
    @Override
    public long read(ByteBuffer[] dsts, int offset, int length) throws IOException {
        java.util.Objects.checkFromIndexSize(offset, length, dsts.length);
        checkConnected();
        if (inputShut && SocketsRt.found()) {
            return -1;
        }
        Buffers.checkWritable(dsts, offset, length);
        byte[] b = new byte[Buffers.remaining(dsts, offset, length)];
        if (b.length == 0) {
            return 0;
        }
        int n = blocking
                ? SocketsRt.interruptibly(this, () -> SocketsRt.read(id, b, 0, b.length, 0))
                : SocketsRt.readNow(id, b, 0, b.length);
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

    /** One write to the connection of what the buffers hold in turn; what a short one leaves stays in them. */
    @Override
    public long write(ByteBuffer[] srcs, int offset, int length) throws IOException {
        java.util.Objects.checkFromIndexSize(offset, length, srcs.length);
        checkConnected();
        if (outputShut && SocketsRt.found()) {
            throw new java.nio.channels
                    .AsynchronousCloseException(); // The JDK's, blocking or not; the channel stays open.
        }
        int[] starts = Buffers.positions(srcs, offset, length);
        byte[] b = Buffers.gather(srcs, offset, length);
        if (blocking) {
            return SocketsRt.interruptibly(this, () -> {
                SocketsRt.write(id, b, 0, b.length);
                return b.length;
            });
        }
        int n = SocketsRt.writeNow(id, b, 0, b.length);
        Buffers.giveBack(b.length - n, srcs, offset, length, starts);
        return n;
    }

    @Override
    public long write(ByteBuffer[] srcs) throws IOException {
        return write(srcs, 0, srcs.length);
    }

    public SocketChannel shutdownInput() throws IOException {
        checkConnected();
        if (!SocketsRt.shutdownInput(this, id)) {
            checkConnected(); // Again: nothing.
        }
        inputShut = true;
        return this;
    }

    public SocketChannel shutdownOutput() throws IOException {
        checkConnected();
        if (!SocketsRt.shutdownOutput(this, id)) {
            checkConnected(); // Again: nothing.
        }
        outputShut = true;
        return this;
    }

    public determino.replace.java.net.Socket socket() {
        if (socket == null) {
            socket = determino.replace.java.net.Socket.ofChannel(this);
        }
        return socket;
    }

    /** Not the JDK's: the connection the channel has, or -1 (for its {@code socket()}). */
    public static int $determino$connection(SocketChannel c) {
        return c.id;
    }

    @Override
    public SocketChannel bind(SocketAddress local) throws IOException {
        if ($determino$closed()) {
            throw new ClosedChannelException();
        }
        return this; // The local address is chosen at connect.
    }

    @Override
    public SocketAddress getLocalAddress() throws IOException {
        SocketsRt.asks(this);
        return id < 0
                ? null
                : new InetSocketAddress(SocketsRt.address(SocketsRt.localHost(id)), SocketsRt.localPort(id));
    }

    public SocketAddress getRemoteAddress() throws IOException {
        SocketsRt.asks(this);
        return id < 0
                ? null
                : new InetSocketAddress(SocketsRt.address(SocketsRt.remoteHost(id)), SocketsRt.remotePort(id));
    }

    @Override
    public <T> SocketChannel setOption(SocketOption<T> name, T value) throws IOException {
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
        return (T) options.getOrDefault(name, nz.rd.determino.internal.sandbox.ChannelOptions.defaultOf(false, name));
    }

    @Override
    public Set<SocketOption<?>> supportedOptions() {
        return nz.rd.determino.internal.sandbox.ChannelOptions.SOCKET;
    }

    @Override
    protected void $determino$option(boolean sets) {
        if (id >= 0) {
            SocketsRt.option(this, id, sets);
        } else if (sets) {
            SocketsRt.sets(this);
        } else {
            SocketsRt.asks(this);
        }
    }

    @Override
    protected void implClose() throws IOException {
        if (id >= 0) {
            int linger = (Integer) options.getOrDefault(java.net.StandardSocketOptions.SO_LINGER, -1);
            SocketsRt.close(this, id, linger, $determino$registered());
        } else {
            SocketsRt.sets(this);
        }
    }

    @Override
    public String toString() {
        return "SocketChannel[" + (id < 0 ? "unconnected" : "connected " + id) + (open ? "" : " closed") + "]";
    }
}
