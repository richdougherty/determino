package determino.replace.java.net;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocketImpl;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.SocketException;
import java.net.SocketOption;
import java.net.StandardSocketOptions;
import java.util.Objects;
import java.util.Set;
import nz.rd.determino.internal.sandbox.ChannelOptions;
import nz.rd.determino.internal.sandbox.SocketsRt;

/**
 * The guest's {@code java.net.DatagramSocket} in the sandbox: datagrams the machine carries, each of
 * which may be lost, duplicated or reordered (as the scenario says). A connected socket only sends there, and only
 * keeps what comes from there.
 */
public class DatagramSocket implements java.io.Closeable {
    private int id = -1;
    private int timeout;
    private boolean closed;
    private String connectedHost;
    private int connectedPort = -1;
    private boolean broadcast = true;
    private int sendBuffer = 65536;
    private int receiveBuffer = 65536;
    private boolean reuseAddress;

    public DatagramSocket() throws SocketException {
        this(0);
    }

    public DatagramSocket(int port) throws SocketException {
        bindTo(port);
    }

    public DatagramSocket(int port, InetAddress laddr) throws SocketException {
        bindTo(port);
    }

    public DatagramSocket(SocketAddress bindaddr) throws SocketException {
        if (bindaddr != null) {
            bindTo(((InetSocketAddress) bindaddr).getPort());
        }
    }

    private DatagramSocket(determino.replace.java.nio.channels.DatagramChannel channel) {
        this.channel = channel;
    }

    /** The channel that made this socket ({@code DatagramChannel.socket()}), or null: connected and closed as one. */
    private determino.replace.java.nio.channels.DatagramChannel channel;

    /** A socket over a channel's endpoint ({@code DatagramChannel.socket()}), not a JDK method. */
    public static DatagramSocket $determino$adapt(determino.replace.java.nio.channels.DatagramChannel channel) {
        return new DatagramSocket(channel);
    }

    /** The endpoint, the channel's if one made this socket; -1 until it is bound. */
    private int id() {
        return channel != null ? channel.$determino$id() : id;
    }

    private String remoteHost() {
        return channel != null ? channel.$determino$remoteHost() : connectedHost;
    }

    private int remotePort() {
        return channel != null ? channel.$determino$remotePort() : connectedPort;
    }

    /** Before it says something of itself, or of the channel it is a view of: a step on that. */
    private void asks() {
        SocketsRt.asks(channel != null ? channel : this);
    }

    /** Before an option is read or ({@code sets}) set: its step, or a close by another thread would seem no race. */
    private void checkOpen(boolean sets) throws SocketException {
        if (id() >= 0) {
            SocketsRt.udpOption(channel != null ? channel : this, id(), sets);
        } else if (sets) {
            SocketsRt.sets(channel != null ? channel : this);
        } else {
            asks();
        }
        if (shut() && SocketsRt.found()) {
            throw new SocketException("Socket is closed");
        }
    }

    private void bindTo(int port) throws SocketException {
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("Port out of range:" + port);
        }
        try {
            if (channel != null) {
                channel.bind(port == 0 ? null : new InetSocketAddress(port));
                return;
            }
            id = SocketsRt.udpBind(this, port);
        } catch (SocketException e) {
            throw e;
        } catch (IOException e) {
            throw new SocketException(e.getMessage());
        }
    }

    public void bind(SocketAddress addr) throws SocketException {
        checkOpen(false);
        if (id() >= 0) {
            throw new SocketException("already bound");
        }
        bindTo(addr == null ? 0 : ((InetSocketAddress) addr).getPort());
    }

    /** As the JDK's: used before it is bound, it is bound to a port the system picks. */
    private void ensureBound() throws SocketException {
        if (id() < 0) {
            bindTo(0);
        }
    }

    public void connect(InetAddress address, int port) {
        try {
            connect(new InetSocketAddress(address, port));
        } catch (SocketException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    public void connect(SocketAddress addr) throws SocketException {
        InetSocketAddress a = (InetSocketAddress) addr;
        if (a.isUnresolved() && SocketsRt.unresolvable(a.getHostString())) {
            throw new SocketException("Unresolved address");
        }
        if (shut() && SocketsRt.found()) {
            return; // As the JDK's: quietly nothing.
        }
        ensureBound();
        String host = a.getAddress() != null ? SocketsRt.hostOf(a.getAddress()) : a.getHostString();
        try {
            if (channel != null) {
                channel.disconnect();
                channel.connect(a);
                return;
            }
            SocketsRt.udpConnect(this, id(), host, a.getPort());
        } catch (SocketException e) {
            throw e;
        } catch (IOException e) {
            throw new SocketException(e.getMessage());
        }
        connectedHost = host;
        connectedPort = a.getPort();
    }

    public void disconnect() {
        if (remoteHost() == null || shut()) {
            return;
        }
        try {
            if (channel != null) {
                channel.disconnect();
                return;
            }
            SocketsRt.udpConnect(this, id(), null, -1);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        connectedHost = null;
        connectedPort = -1;
    }

    public boolean isBound() {
        asks();
        return id() >= 0;
    }

    public boolean isConnected() {
        asks();
        return remoteHost() != null;
    }

    public InetAddress getInetAddress() {
        asks();
        return address();
    }

    private InetAddress address() {
        return remoteHost() == null ? null : SocketsRt.known(remoteHost());
    }

    public int getPort() {
        asks();
        return remotePort();
    }

    public SocketAddress getRemoteSocketAddress() {
        asks();
        return remoteHost() == null ? null : new InetSocketAddress(address(), remotePort());
    }

    public SocketAddress getLocalSocketAddress() {
        asks();
        return id() < 0 || shut() ? null : new InetSocketAddress(localAddress(), localPort());
    }

    /** Closed, null; not bound yet, the wildcard address. */
    public InetAddress getLocalAddress() {
        asks();
        return localAddress();
    }

    private InetAddress localAddress() {
        return shut()
                ? null
                : id() < 0 ? new InetSocketAddress(0).getAddress() : SocketsRt.known(SocketsRt.udpHost(id()));
    }

    /** Closed, -1; not bound yet, 0. */
    public int getLocalPort() {
        asks();
        return localPort();
    }

    private int localPort() {
        return shut() ? -1 : id() < 0 ? 0 : SocketsRt.udpPort(id());
    }

    public void send(DatagramPacket p) throws IOException {
        checkBlocking();
        String host = remoteHost();
        int port = remotePort();
        if (p.getAddress() != null) {
            String to = SocketsRt.hostOf(p.getAddress());
            if (host != null && (!host.equals(to) || port != p.getPort())) {
                throw new IllegalArgumentException("Connected and packet address differ");
            }
            host = to;
            port = p.getPort();
        } else if (host == null) {
            throw new IllegalArgumentException("Address not set");
        }
        ensureBound();
        byte[] data = java.util.Arrays.copyOfRange(p.getData(), p.getOffset(), p.getOffset() + p.getLength());
        SocketsRt.udpSend(id(), data, host, port);
    }

    public void receive(DatagramPacket p) throws IOException {
        checkBlocking();
        ensureBound();
        String[] from = new String[1];
        byte[] data = SocketsRt.udpReceive(id(), timeout, from);
        SocketsRt.received(p, data, from);
    }

    /** For a send or a receive: open, and (a channel's) blocking. */
    private void checkBlocking() throws SocketException {
        if (shut() && SocketsRt.found()) {
            throw new SocketException("Socket closed");
        }
        if (channel != null && !channel.$determino$isBlocking()) {
            throw new java.nio.channels.IllegalBlockingModeException();
        }
    }

    public void setSoTimeout(int timeout) throws SocketException {
        if (timeout < 0) {
            throw new IllegalArgumentException("timeout < 0");
        }
        checkOpen(true);
        this.timeout = timeout;
    }

    public int getSoTimeout() throws SocketException {
        checkOpen(false);
        return timeout;
    }

    public void setBroadcast(boolean on) {
        SocketsRt.sets(channel != null ? channel : this);
        broadcast = on;
    }

    public boolean getBroadcast() {
        asks();
        return broadcast;
    }

    public void setSendBufferSize(int size) throws SocketException {
        if (size <= 0) {
            throw new IllegalArgumentException("Invalid value");
        }
        SocketsRt.sets(channel != null ? channel : this);
        sendBuffer = size;
    }

    public int getSendBufferSize() throws SocketException {
        checkOpen(false);
        return sendBuffer;
    }

    public void setReceiveBufferSize(int size) throws SocketException {
        if (size <= 0) {
            throw new IllegalArgumentException("Invalid value");
        }
        SocketsRt.sets(channel != null ? channel : this);
        receiveBuffer = size;
    }

    public int getReceiveBufferSize() throws SocketException {
        checkOpen(false);
        return receiveBuffer;
    }

    public void setReuseAddress(boolean on) {
        SocketsRt.sets(channel != null ? channel : this);
        reuseAddress = on;
    }

    public boolean getReuseAddress() {
        asks();
        return reuseAddress;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        if (channel != null) {
            try {
                channel.close();
            } catch (IOException e) {
                // As the JDK's adaptor: close quietly.
            }
        } else if (id() >= 0) {
            SocketsRt.udpClose(this, id()); // Its step first, then what other threads see of it.
        } else {
            SocketsRt.sets(this);
        }
        closed = true;
    }

    public boolean isClosed() {
        asks();
        return shut();
    }

    /** What {@link #isClosed} says, as this class's own calls ask it: no step. */
    private boolean shut() {
        return closed || channel != null && !channel.$determino$isOpen();
    }

    // ---- JDK 9's SocketOption API ({@code getOption}, {@code setOption}): the options above, by name ----

    /** The options {@link #setOption} and {@link #getOption} take: those of {@code java.net.DatagramSocket}. */
    public Set<SocketOption<?>> supportedOptions() {
        return ChannelOptions.CLASSIC_DATAGRAM;
    }

    public <T> DatagramSocket setOption(SocketOption<T> name, T value) throws SocketException {
        Objects.requireNonNull(name);
        if (value == null) {
            throw new IllegalArgumentException("Invalid value 'null' for " + name);
        }
        if (name == StandardSocketOptions.SO_RCVBUF) {
            setReceiveBufferSize((Integer) value);
        } else if (name == StandardSocketOptions.SO_SNDBUF) {
            setSendBufferSize((Integer) value);
        } else if (name == StandardSocketOptions.SO_REUSEADDR) {
            setReuseAddress((Boolean) value);
        } else if (name == StandardSocketOptions.SO_BROADCAST) {
            setBroadcast((Boolean) value);
        } else if (name == StandardSocketOptions.IP_TOS) {
            // Kept by the JDK's socket, not the run's network: accepted, and read back as 0.
        } else {
            throw new UnsupportedOperationException("'" + name + "' not supported");
        }
        return this;
    }

    @SuppressWarnings("unchecked")
    public <T> T getOption(SocketOption<T> name) throws SocketException {
        Objects.requireNonNull(name);
        Object value;
        if (name == StandardSocketOptions.SO_RCVBUF) {
            value = getReceiveBufferSize();
        } else if (name == StandardSocketOptions.SO_SNDBUF) {
            value = getSendBufferSize();
        } else if (name == StandardSocketOptions.SO_REUSEADDR) {
            value = getReuseAddress();
        } else if (name == StandardSocketOptions.SO_BROADCAST) {
            value = getBroadcast();
        } else if (name == StandardSocketOptions.IP_TOS) {
            value = 0;
        } else {
            throw new UnsupportedOperationException("'" + name + "' not supported");
        }
        return (T) value;
    }

    // ---- The rest of java.net.DatagramSocket's public API ----

    private int trafficClass;

    /** The channel that made this socket ({@code DatagramChannel.socket()}), or null. */
    public determino.replace.java.nio.channels.DatagramChannel getChannel() {
        return channel;
    }

    public void setTrafficClass(int tc) throws SocketException {
        if (tc < 0 || tc > 255) {
            throw new IllegalArgumentException("tc is out of range 0 -- 255");
        }
        SocketsRt.sets(channel != null ? channel : this);
        trafficClass = tc;
    }

    public int getTrafficClass() throws SocketException {
        asks();
        return trafficClass;
    }

    /** An implementation of the program's own: the run's network has none, so there is nothing to make a socket of. */
    protected DatagramSocket(DatagramSocketImpl impl) {
        nz.rd.determino.internal.sandbox.Rt.unsupported(
                "java.net.DatagramSocket with a DatagramSocketImpl of the program's own (not modelled)");
    }

    /** Multicast groups: the run's network has none, so joining and leaving one do nothing. */
    public void joinGroup(SocketAddress mcastaddr, NetworkInterface netIf) throws IOException {}

    public void leaveGroup(SocketAddress mcastaddr, NetworkInterface netIf) throws IOException {}
}
