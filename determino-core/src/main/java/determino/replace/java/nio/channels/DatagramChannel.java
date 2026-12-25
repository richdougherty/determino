package determino.replace.java.nio.channels;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.SocketOption;
import java.nio.ByteBuffer;
import java.nio.channels.AlreadyBoundException;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.NotYetConnectedException;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import nz.rd.determino.internal.sandbox.JdkCallsRt;
import nz.rd.determino.internal.sandbox.SocketsRt;

/**
 * The guest's {@code java.nio.channels.DatagramChannel} in the sandbox, over the machine's datagrams
 * (each may be lost, duplicated or reordered, as the scenario says). Bound on first use if it isn't yet; a
 * connected channel only sends there, and drops what comes from anywhere else. A send never waits.
 */
public class DatagramChannel extends determino.replace.java.nio.channels.spi.AbstractSelectableChannel
        implements java.nio.channels.ByteChannel,
                java.nio.channels.ScatteringByteChannel,
                java.nio.channels.GatheringByteChannel,
                java.nio.channels.NetworkChannel {
    private int id = -1;
    private String connectedHost;
    private int connectedPort = -1;
    private final Map<SocketOption<?>, Object> options = new HashMap<>();

    protected DatagramChannel() {}

    public static DatagramChannel open() throws IOException {
        return new DatagramChannel();
    }

    public static DatagramChannel open(java.net.ProtocolFamily family) throws IOException {
        return new DatagramChannel();
    }

    @Override
    public final int validOps() {
        return SelectionKey.OP_READ | SelectionKey.OP_WRITE;
    }

    @Override
    protected int readyOps() {
        if (!open) {
            return validOps();
        }
        return (id >= 0 && SocketsRt.udpReadable(id) ? SelectionKey.OP_READ : 0) | SelectionKey.OP_WRITE;
    }

    private void checkOpen() throws ClosedChannelException {
        if ($determino$closed()) {
            throw new ClosedChannelException();
        }
    }

    private void ensureBound() throws IOException {
        if (id < 0) {
            id = SocketsRt.udpBind(this, 0);
        }
    }

    @Override
    public DatagramChannel bind(SocketAddress local) throws IOException {
        checkOpen();
        if (id >= 0) {
            throw new AlreadyBoundException();
        }
        id = SocketsRt.udpBind(this, local == null ? 0 : ((InetSocketAddress) local).getPort());
        return this;
    }

    private determino.replace.java.net.DatagramSocket socket;

    /** The endpoint, or -1 if it isn't bound: for {@link #socket()}'s view, not a JDK method. */
    public int $determino$id() {
        return id;
    }

    /** The socket view of this channel: the same endpoint, bound once either is, connected where the channel is. */
    public determino.replace.java.net.DatagramSocket socket() {
        if (socket == null) {
            socket = determino.replace.java.net.DatagramSocket.$determino$adapt(this);
        }
        return socket;
    }

    public DatagramChannel connect(SocketAddress remote) throws IOException {
        checkOpen();
        InetSocketAddress a = (InetSocketAddress) remote;
        if (connectedHost != null) {
            throw new java.nio.channels.AlreadyConnectedException();
        }
        if (a.isUnresolved() && SocketsRt.unresolvable(a.getHostString())) {
            throw new java.nio.channels.UnresolvedAddressException();
        }
        ensureBound();
        String host = a.getAddress() != null ? SocketsRt.hostOf(a.getAddress()) : a.getHostString();
        SocketsRt.udpConnect(this, id, host, a.getPort());
        connectedHost = host;
        connectedPort = a.getPort();
        return this;
    }

    public DatagramChannel disconnect() throws IOException {
        if (connectedHost != null && open) {
            SocketsRt.udpConnect(this, id, null, -1);
            connectedHost = null;
            connectedPort = -1;
        }
        return this;
    }

    /** Where it is connected, or null: for {@link #socket()}'s view, not a JDK method. */
    public String $determino$remoteHost() {
        return connectedHost;
    }

    public int $determino$remotePort() {
        return connectedPort;
    }

    public boolean isConnected() {
        SocketsRt.asks(this);
        return open && connectedHost != null;
    }

    @Override
    public SocketAddress getLocalAddress() throws IOException {
        SocketsRt.asks(this);
        checkOpen();
        return id < 0 ? null : new InetSocketAddress(SocketsRt.known(SocketsRt.udpHost(id)), SocketsRt.udpPort(id));
    }

    public SocketAddress getRemoteAddress() throws IOException {
        SocketsRt.asks(this);
        checkOpen();
        return connectedHost == null ? null : new InetSocketAddress(SocketsRt.known(connectedHost), connectedPort);
    }

    /**
     * The next datagram into {@code dst} (what doesn't fit is dropped, as UDP does) and where it came from; null if
     * the channel is non-blocking and there is none.
     */
    public SocketAddress receive(ByteBuffer dst) throws IOException {
        checkOpen();
        ensureBound();
        String[] from = new String[1];
        byte[] data = blocking
                ? SocketsRt.interruptibly(this, () -> SocketsRt.udpReceive(id, 0, from))
                : SocketsRt.udpReceiveNow(id, from);
        if (data == null) {
            return null;
        }
        int n = Math.min(data.length, dst.remaining());
        JdkCallsRt.copyUsesBuffer(dst, n, true);
        dst.put(data, 0, n);
        int colon = from[0].lastIndexOf(':');
        return new InetSocketAddress(
                SocketsRt.known(from[0].substring(0, colon)), Integer.parseInt(from[0].substring(colon + 1)));
    }

    /** Sends what remains of {@code src} as one datagram: all of it, at once. */
    public int send(ByteBuffer src, SocketAddress target) throws IOException {
        checkOpen();
        InetSocketAddress a = (InetSocketAddress) target;
        String host = a.getAddress() != null ? SocketsRt.hostOf(a.getAddress()) : a.getHostString();
        if (connectedHost != null && (!connectedHost.equals(host) || connectedPort != a.getPort())) {
            throw new java.nio.channels.AlreadyConnectedException();
        }
        ensureBound();
        byte[] data = new byte[src.remaining()];
        JdkCallsRt.copyUsesBuffer(src, data.length, false);
        src.get(data);
        if (blocking) {
            SocketsRt.interruptibly(this, () -> {
                SocketsRt.udpSend(id, data, host, a.getPort());
                return null;
            });
        } else {
            SocketsRt.udpSend(id, data, host, a.getPort());
        }
        return data.length;
    }

    private void checkConnected() throws IOException {
        checkOpen();
        if (connectedHost == null) {
            throw new NotYetConnectedException();
        }
    }

    @Override
    public int read(ByteBuffer dst) throws IOException {
        checkConnected();
        int before = dst.position();
        return receive(dst) == null ? 0 : dst.position() - before;
    }

    @Override
    public long read(ByteBuffer[] dsts, int offset, int length) throws IOException {
        checkConnected();
        int total = 0;
        for (int i = offset; i < offset + length; i++) {
            total += dsts[i].remaining();
        }
        ByteBuffer one = ByteBuffer.allocate(total);
        if (receive(one) == null) {
            return 0;
        }
        one.flip();
        long n = one.remaining();
        for (int i = offset; i < offset + length && one.hasRemaining(); i++) {
            int k = Math.min(dsts[i].remaining(), one.remaining());
            ByteBuffer slice = one.slice();
            slice.limit(k);
            dsts[i].put(slice);
            one.position(one.position() + k);
        }
        return n;
    }

    @Override
    public long read(ByteBuffer[] dsts) throws IOException {
        return read(dsts, 0, dsts.length);
    }

    @Override
    public int write(ByteBuffer src) throws IOException {
        checkConnected();
        return send(src, new InetSocketAddress(SocketsRt.known(connectedHost), connectedPort));
    }

    @Override
    public long write(ByteBuffer[] srcs, int offset, int length) throws IOException {
        checkConnected();
        int total = 0;
        for (int i = offset; i < offset + length; i++) {
            total += srcs[i].remaining();
        }
        ByteBuffer one = ByteBuffer.allocate(total);
        for (int i = offset; i < offset + length; i++) {
            one.put(srcs[i]);
        }
        return write(one.flip());
    }

    @Override
    public long write(ByteBuffer[] srcs) throws IOException {
        return write(srcs, 0, srcs.length);
    }

    @Override
    public <T> DatagramChannel setOption(SocketOption<T> name, T value) throws IOException {
        $determino$option(true);
        checkOpen();
        nz.rd.determino.internal.sandbox.ChannelOptions.check(supportedOptions(), name, value);
        options.put(name, value);
        return this;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T getOption(SocketOption<T> name) throws IOException {
        $determino$option(false);
        checkOpen();
        nz.rd.determino.internal.sandbox.ChannelOptions.supported(supportedOptions(), name);
        return (T) options.getOrDefault(name, nz.rd.determino.internal.sandbox.ChannelOptions.defaultOf(false, name));
    }

    @Override
    public Set<SocketOption<?>> supportedOptions() {
        return nz.rd.determino.internal.sandbox.ChannelOptions.DATAGRAM;
    }

    @Override
    protected void $determino$option(boolean sets) {
        if (id >= 0) {
            SocketsRt.udpOption(this, id, sets);
        } else if (sets) {
            SocketsRt.sets(this);
        } else {
            SocketsRt.asks(this);
        }
    }

    @Override
    protected void implClose() throws IOException {
        if (id >= 0) {
            SocketsRt.udpClose(this, id);
        } else {
            SocketsRt.sets(this);
        }
    }

    @Override
    public String toString() {
        return "DatagramChannel[" + (id < 0 ? "unbound" : "bound " + id) + (connectedHost == null ? "" : " connected")
                + (open ? "" : " closed") + "]";
    }
}
