package determino.replace.java.net;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.SocketException;
import java.net.SocketImpl;
import java.net.SocketImplFactory;
import java.net.SocketOption;
import java.net.StandardSocketOptions;
import java.util.Objects;
import java.util.Set;
import nz.rd.determino.internal.sandbox.ChannelOptions;
import nz.rd.determino.internal.sandbox.SocketsRt;

/** The guest's {@code java.net.ServerSocket} in the sandbox: a listener the machine keeps. */
public class ServerSocket implements java.io.Closeable {
    private int id = -1;
    private int timeout;
    private boolean closed;
    private boolean reuseAddress;
    private int receiveBuffer = 65536;

    public ServerSocket() {}

    /** The channel this is the {@code socket()} of, or null: its listener is the channel's, bound before or after. */
    private determino.replace.java.nio.channels.ServerSocketChannel channel;

    /** A view of a channel's listener (its {@code socket()}): binding it binds the channel, as the JDK's adaptor does. */
    public static ServerSocket ofChannel(determino.replace.java.nio.channels.ServerSocketChannel channel) {
        ServerSocket s = new ServerSocket();
        s.channel = channel;
        return s;
    }

    private int id() {
        return channel != null ? channel.listenerId() : id;
    }

    private static int inRange(int port) {
        if (port < 0 || port > 0xFFFF) {
            throw new IllegalArgumentException("Port value out of range: " + port);
        }
        return port;
    }

    public ServerSocket(int port) throws IOException {
        bind(new InetSocketAddress(inRange(port)));
    }

    public ServerSocket(int port, int backlog) throws IOException {
        bind(new InetSocketAddress(inRange(port)), backlog);
    }

    public ServerSocket(int port, int backlog, InetAddress bindAddr) throws IOException {
        bind(new InetSocketAddress(bindAddr, inRange(port)), backlog);
    }

    /** An implementation of the program's own: the run's network has none, so there is nothing to make a socket of. */
    protected ServerSocket(SocketImpl impl) throws SocketException {
        nz.rd.determino.internal.sandbox.Rt.unsupported(
                "java.net.ServerSocket with a SocketImpl of the program's own (not modelled)");
    }

    /** The JVM's one factory for socket implementations: not a thing of a run's, so refused by name. */
    public static void setSocketImplFactory(SocketImplFactory factory) throws IOException {
        nz.rd.determino.internal.sandbox.Rt.unsupported(
                "java.net.ServerSocket.setSocketImplFactory (the JVM's own, once per JVM; not modelled per run)");
    }

    public void bind(SocketAddress endpoint) throws IOException {
        bind(endpoint, 50);
    }

    public void bind(SocketAddress endpoint, int backlog) throws IOException {
        if (closed && SocketsRt.found()) {
            throw new SocketException("Socket is closed");
        }
        if (id() >= 0) {
            throw new SocketException("Already bound");
        }
        if (channel != null) {
            channel.bind(endpoint, backlog);
            return;
        }
        InetSocketAddress a = endpoint == null ? new InetSocketAddress(0) : (InetSocketAddress) endpoint;
        id = SocketsRt.listen(
                this, a.getAddress() == null ? a.getHostString() : SocketsRt.hostOf(a.getAddress()), a.getPort());
    }

    public Socket accept() throws IOException {
        if (shut() && SocketsRt.found()) {
            throw new SocketException("Socket is closed");
        }
        if (id() < 0) {
            throw new SocketException("Socket is not bound yet");
        }
        if (channel != null && !channel.$determino$isBlocking()) {
            throw new java.nio.channels.IllegalBlockingModeException();
        }
        return new Socket(SocketsRt.accept(id(), timeout));
    }

    @Override
    public void close() throws IOException {
        if (channel != null) {
            channel.close(); // The adaptor's close is the channel's.
            closed = true;
            return;
        }
        if (!closed) {
            if (id() >= 0) {
                SocketsRt.closeListener(this, id()); // Its step first, then what other threads see of it.
            } else {
                SocketsRt.sets(this);
            }
            closed = true;
        }
    }

    /** Before it says something of itself, or of the channel it is a view of: a step on that. */
    private void asks() {
        SocketsRt.asks(channel != null ? channel : this);
    }

    public boolean isClosed() {
        asks();
        return shut();
    }

    /** What {@link #isClosed} says, as this class's own calls ask it: no step. */
    private boolean shut() {
        return closed || channel != null && !channel.$determino$isOpen();
    }

    public boolean isBound() {
        asks();
        return id() >= 0;
    }

    public int getLocalPort() {
        asks();
        return port();
    }

    private int port() {
        return id() < 0 ? -1 : SocketsRt.listenerPort(id());
    }

    public InetAddress getInetAddress() {
        asks();
        return address();
    }

    private InetAddress address() {
        return id() < 0 ? null : SocketsRt.known(SocketsRt.listenerHost(id()));
    }

    public SocketAddress getLocalSocketAddress() {
        asks();
        return id() < 0 ? null : new InetSocketAddress(address(), port());
    }

    /** Before an option is read or ({@code sets}) set: its step, or a close by another thread would seem no race. */
    private void checkOpen(boolean sets) throws SocketException {
        if (id() >= 0) {
            SocketsRt.listenerOption(channel != null ? channel : this, id(), sets);
        } else if (sets) {
            SocketsRt.sets(channel != null ? channel : this);
        } else {
            asks();
        }
        if (shut() && SocketsRt.found()) {
            throw new SocketException("Socket is closed");
        }
    }

    public void setSoTimeout(int timeoutMillis) throws SocketException {
        checkOpen(true);
        if (timeoutMillis < 0) {
            throw new IllegalArgumentException("timeout < 0");
        }
        timeout = timeoutMillis;
    }

    public int getSoTimeout() throws SocketException {
        checkOpen(false);
        return timeout;
    }

    public void setReuseAddress(boolean on) throws SocketException {
        checkOpen(true);
        reuseAddress = on;
    }

    public boolean getReuseAddress() throws SocketException {
        checkOpen(false);
        return reuseAddress;
    }

    public void setReceiveBufferSize(int size) throws SocketException {
        checkOpen(true);
        if (size <= 0) {
            throw new IllegalArgumentException("Invalid value");
        }
        receiveBuffer = size;
    }

    public int getReceiveBufferSize() throws SocketException {
        checkOpen(false);
        return receiveBuffer;
    }

    @Override
    public String toString() {
        return id() < 0 ? "ServerSocket[unbound]" : "ServerSocket[addr=" + address() + ",localport=" + port() + "]";
    }

    // ---- JDK 9's SocketOption API ({@code getOption}, {@code setOption}): the options above, by name ----

    /** The options {@link #setOption} and {@link #getOption} take: those of {@code java.net.ServerSocket}. */
    public Set<SocketOption<?>> supportedOptions() {
        return ChannelOptions.CLASSIC_SERVER;
    }

    public <T> ServerSocket setOption(SocketOption<T> name, T value) throws SocketException {
        Objects.requireNonNull(name);
        if (value == null) {
            throw new IllegalArgumentException("Invalid value 'null' for " + name);
        }
        if (name == StandardSocketOptions.SO_RCVBUF) {
            setReceiveBufferSize((Integer) value);
        } else if (name == StandardSocketOptions.SO_REUSEADDR) {
            setReuseAddress((Boolean) value);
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
        } else if (name == StandardSocketOptions.SO_REUSEADDR) {
            value = getReuseAddress();
        } else if (name == StandardSocketOptions.IP_TOS) {
            value = 0;
        } else {
            throw new UnsupportedOperationException("'" + name + "' not supported");
        }
        return (T) value;
    }

    // ---- The rest of java.net.ServerSocket's public API ----

    /** The channel this is the {@code socket()} of, or null for a listener made as a server socket. */
    public determino.replace.java.nio.channels.ServerSocketChannel getChannel() {
        return channel;
    }

    /** A hint the JDK keeps to itself: the run's network has no use for it. */
    public void setPerformancePreferences(int connectionTime, int latency, int bandwidth) {}
}
