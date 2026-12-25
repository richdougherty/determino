package determino.replace.java.net;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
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

/**
 * The guest's {@code java.net.Socket} in the sandbox (it is loaded under that name, inside): a handle
 * on a connection the machine keeps ({@code nz.rd.determino.internal.sandbox.Net}). Options that tune a real stack are kept and
 * do nothing.
 */
public class Socket implements java.io.Closeable {
    private int id = -1;
    private int timeout;
    private boolean closed;
    /** A connect that failed closes the JDK's socket, though {@link #isClosed} doesn't say so: another can't succeed. */
    private boolean connectFailed;

    private boolean inputShut;
    private boolean tcpNoDelay;
    private boolean keepAlive;
    private boolean reuseAddress;
    private int linger = -1;
    private int sendBuffer = 65536;
    private int receiveBuffer = 65536;
    private InputStream in;
    private OutputStream out;
    /** For a channel's {@code socket()}: the channel it is a view of, whose connection and state it follows. */
    private determino.replace.java.nio.channels.SocketChannel channel;

    public Socket() {}

    public Socket(String host, int port) throws IOException {
        connect(SocketsRt.socketAddress(host, port));
    }

    public Socket(InetAddress address, int port) throws IOException {
        connect(new InetSocketAddress(address, port));
    }

    /** Made by an accept: already connected. */
    Socket(int id) {
        this.id = id;
    }

    /** Not the JDK's: the connection a socket is a handle on, for a TLS socket layered over it. */
    public static int $determino$connection(Socket s) {
        return s.id();
    }

    /** Not the JDK's: makes this socket a handle on a connection it didn't open (a TLS socket over an accepted one). */
    protected final void $determino$adopt(int connection) {
        this.id = connection;
    }

    /**
     * A channel's {@code socket()}: a view of it, connected when it is (taken before its connect, as ZooKeeper's
     * client does, too) and closed with it; a connect or close through the view is the channel's.
     */
    public static Socket ofChannel(determino.replace.java.nio.channels.SocketChannel channel) {
        Socket s = new Socket();
        s.channel = channel;
        return s;
    }

    /** The connection: the channel's, for a view of one. */
    private int id() {
        return channel != null ? determino.replace.java.nio.channels.SocketChannel.$determino$connection(channel) : id;
    }

    public void bind(SocketAddress bindpoint) throws IOException {
        // A local address is chosen at connect.
    }

    public void connect(SocketAddress endpoint) throws IOException {
        connect(endpoint, 0);
    }

    public void connect(SocketAddress address, int timeoutMillis) throws IOException {
        if (address == null) {
            throw new IllegalArgumentException("connect: The address can't be null");
        }
        if (timeoutMillis < 0) {
            throw new IllegalArgumentException("connect: timeout can't be negative");
        }
        if (channel != null) {
            if ($determino$shut() && SocketsRt.found()) {
                throw new SocketException("Socket is closed");
            }
            if (id() >= 0) {
                throw SocketsRt.alreadyConnected();
            }
            channel.connect(address);
            return;
        }
        if (closed && SocketsRt.found()) {
            throw new SocketException("Socket is closed");
        }
        if (id >= 0) {
            throw SocketsRt.alreadyConnected();
        }
        if (!(address instanceof InetSocketAddress a)) {
            throw new IllegalArgumentException("Unsupported address type");
        }
        if (connectFailed) {
            throw new SocketException("Socket closed");
        }
        String host = a.getAddress() != null ? SocketsRt.hostOf(a.getAddress()) : a.getHostString();
        try {
            id = SocketsRt.connect(this, host, a.getPort(), timeoutMillis);
        } catch (java.net.UnknownHostException e) {
            throw e; // Never tried.
        } catch (IOException e) {
            connectFailed = true;
            throw e;
        }
    }

    public InputStream getInputStream() throws IOException {
        SocketsRt.option(channel != null ? channel : this, id(), false);
        check();
        if (inputShut) {
            throw new SocketException("Socket input is shutdown");
        }
        if (in == null) {
            in = new InputStream() {
                @Override
                public int read() throws IOException {
                    byte[] one = new byte[1];
                    int n = read(one, 0, 1);
                    return n < 0 ? -1 : one[0] & 0xff;
                }

                @Override
                public int read(byte[] b, int off, int len) throws IOException {
                    java.util.Objects.checkFromIndexSize(off, len, b.length);
                    if (inputShut && SocketsRt.found()) {
                        return -1;
                    }
                    return SocketsRt.read(id(), b, off, len, timeout);
                }

                @Override
                public int available() throws IOException {
                    return SocketsRt.available(id());
                }

                @Override
                public void close() throws IOException {
                    Socket.this.close();
                }
            };
        }
        return in;
    }

    public OutputStream getOutputStream() throws IOException {
        SocketsRt.option(channel != null ? channel : this, id(), false);
        check();
        if (out == null) {
            out = new OutputStream() {
                @Override
                public void write(int b) throws IOException {
                    write(new byte[] {(byte) b}, 0, 1);
                }

                @Override
                public void write(byte[] b, int off, int len) throws IOException {
                    if (outputShut && SocketsRt.found()) {
                        throw new SocketException("Socket output is shutdown");
                    }
                    java.util.Objects.checkFromIndexSize(off, len, b.length);
                    SocketsRt.write(id(), b, off, len);
                }

                @Override
                public void close() throws IOException {
                    Socket.this.close();
                }
            };
        }
        return out;
    }

    private void check() throws SocketException {
        if ($determino$shut() && SocketsRt.found()) {
            throw new SocketException("Socket is closed");
        }
        if (id() < 0) {
            throw new SocketException("Socket is not connected");
        }
    }

    @Override
    public void close() throws IOException {
        if (channel != null) {
            channel.close();
            closed = true;
            return;
        }
        if (!closed) {
            if (id >= 0) {
                SocketsRt.close(this, id, linger, true); // Its step first, then what other threads see of it.
            } else {
                SocketsRt.sets(this);
            }
            closed = true;
        }
    }

    public void shutdownInput() throws IOException {
        check();
        if (channel != null) {
            channel.shutdownInput();
        } else if (!SocketsRt.shutdownInput(this, id())) {
            check();
            throw new SocketException("Socket input is already shutdown");
        }
        inputShut = true;
    }

    private boolean outputShut;

    public void shutdownOutput() throws IOException {
        check();
        if (channel != null) {
            channel.shutdownOutput();
        } else if (!SocketsRt.shutdownOutput(this, id())) {
            check();
            throw new SocketException("Socket output is already shutdown");
        }
        outputShut = true;
    }

    /** Before it says something of itself, or of the channel it is a view of: a step on that. */
    private void asks() {
        SocketsRt.asks(channel != null ? channel : this);
    }

    /** Before an option is read or ({@code sets}) set: its step, or a close by another thread would seem no race. */
    private void checkOpen(boolean sets) throws SocketException {
        if (id() >= 0) {
            SocketsRt.option(channel != null ? channel : this, id(), sets);
        } else if (sets) {
            SocketsRt.sets(channel != null ? channel : this);
        } else {
            asks();
        }
        if ($determino$shut() && SocketsRt.found()) {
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

    public boolean isConnected() {
        asks();
        return id() >= 0;
    }

    public boolean isBound() {
        asks();
        return id() >= 0;
    }

    public boolean isClosed() {
        asks();
        return $determino$shut();
    }

    /** Not the JDK's: what {@link #isClosed} says, as this class's own calls ask it, with no step. */
    protected boolean $determino$shut() {
        return closed || channel != null && !channel.$determino$isOpen();
    }

    public boolean isInputShutdown() {
        asks();
        return inputShut;
    }

    public boolean isOutputShutdown() {
        asks();
        return outputShut || channel != null && !channel.$determino$isOpen();
    }

    public int getPort() {
        asks();
        return port();
    }

    private int port() {
        return id() < 0 ? 0 : SocketsRt.remotePort(id());
    }

    public int getLocalPort() {
        asks();
        return localPort();
    }

    private int localPort() {
        return id() < 0 ? -1 : SocketsRt.localPort(id());
    }

    public InetAddress getInetAddress() {
        asks();
        return address();
    }

    private InetAddress address() {
        return id() < 0 ? null : SocketsRt.known(SocketsRt.remoteHost(id()));
    }

    public InetAddress getLocalAddress() {
        asks();
        return localAddress();
    }

    private InetAddress localAddress() {
        // Not bound, the wildcard address, as the JDK's: "for backward compatibility".
        try {
            return id() < 0
                    ? InetAddress.getByAddress(new byte[] {0, 0, 0, 0})
                    : SocketsRt.known(SocketsRt.localHost(id()));
        } catch (java.net.UnknownHostException e) {
            throw new IllegalStateException(e); // A literal address: never.
        }
    }

    public SocketAddress getRemoteSocketAddress() {
        asks();
        return id() < 0 ? null : new InetSocketAddress(address(), port());
    }

    public SocketAddress getLocalSocketAddress() {
        asks();
        return id() < 0 ? null : new InetSocketAddress(localAddress(), localPort());
    }

    public void setTcpNoDelay(boolean on) throws SocketException {
        checkOpen(true);
        tcpNoDelay = on;
    }

    public boolean getTcpNoDelay() throws SocketException {
        checkOpen(false);
        return tcpNoDelay;
    }

    public void setKeepAlive(boolean on) throws SocketException {
        checkOpen(true);
        keepAlive = on;
    }

    public boolean getKeepAlive() throws SocketException {
        checkOpen(false);
        return keepAlive;
    }

    public void setReuseAddress(boolean on) throws SocketException {
        checkOpen(true);
        reuseAddress = on;
    }

    public boolean getReuseAddress() throws SocketException {
        checkOpen(false);
        return reuseAddress;
    }

    public void setSoLinger(boolean on, int seconds) throws SocketException {
        checkOpen(true);
        if (on && seconds < 0) {
            throw new IllegalArgumentException("Invalid value");
        }
        linger = on ? seconds : -1;
    }

    public int getSoLinger() throws SocketException {
        checkOpen(false);
        return linger;
    }

    public void setSendBufferSize(int size) throws SocketException {
        checkOpen(true);
        if (size <= 0) {
            throw new IllegalArgumentException("Invalid value");
        }
        sendBuffer = size;
    }

    public int getSendBufferSize() throws SocketException {
        checkOpen(false);
        return sendBuffer;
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
        return id() < 0
                ? "Socket[unconnected]"
                : "Socket[addr=" + address() + ",port=" + port() + ",localport=" + localPort() + "]";
    }

    // ---- JDK 9's SocketOption API ({@code getOption}, {@code setOption}): the options above, by name ----

    /** The options {@link #setOption} and {@link #getOption} take: those of {@code java.net.Socket}. */
    public Set<SocketOption<?>> supportedOptions() {
        return ChannelOptions.CLASSIC_SOCKET;
    }

    public <T> Socket setOption(SocketOption<T> name, T value) throws SocketException {
        Objects.requireNonNull(name);
        if (name == StandardSocketOptions.SO_LINGER) {
            setSoLinger(value != null, value == null ? 0 : (Integer) value);
        } else if (value == null) {
            throw new IllegalArgumentException("Invalid value 'null' for " + name);
        } else if (name == StandardSocketOptions.SO_KEEPALIVE) {
            setKeepAlive((Boolean) value);
        } else if (name == StandardSocketOptions.SO_SNDBUF) {
            setSendBufferSize((Integer) value);
        } else if (name == StandardSocketOptions.SO_RCVBUF) {
            setReceiveBufferSize((Integer) value);
        } else if (name == StandardSocketOptions.SO_REUSEADDR) {
            setReuseAddress((Boolean) value);
        } else if (name == StandardSocketOptions.TCP_NODELAY) {
            setTcpNoDelay((Boolean) value);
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
        if (name == StandardSocketOptions.SO_KEEPALIVE) {
            value = getKeepAlive();
        } else if (name == StandardSocketOptions.SO_SNDBUF) {
            value = getSendBufferSize();
        } else if (name == StandardSocketOptions.SO_RCVBUF) {
            value = getReceiveBufferSize();
        } else if (name == StandardSocketOptions.SO_REUSEADDR) {
            value = getReuseAddress();
        } else if (name == StandardSocketOptions.SO_LINGER) {
            value = getSoLinger() < 0 ? null : getSoLinger();
        } else if (name == StandardSocketOptions.TCP_NODELAY) {
            value = getTcpNoDelay();
        } else if (name == StandardSocketOptions.IP_TOS) {
            value = 0;
        } else {
            throw new UnsupportedOperationException("'" + name + "' not supported");
        }
        return (T) value;
    }

    // ---- The rest of java.net.Socket's public API ----

    private boolean oobInline;
    private int trafficClass;

    /** The channel this is the {@code socket()} of, or null for a socket made as a socket. */
    public determino.replace.java.nio.channels.SocketChannel getChannel() {
        return channel;
    }

    /** The run's TCP has no urgent data: sent as an ordinary byte, as a receiver with OOB inline off sees it. */
    public void sendUrgentData(int data) throws IOException {
        if ($determino$shut() && SocketsRt.found()) {
            throw new SocketException("Socket is closed");
        }
        if (id() < 0) {
            throw new SocketException("Socket is not connected");
        }
        getOutputStream().write(data);
    }

    public void setOOBInline(boolean on) throws SocketException {
        SocketsRt.sets(channel != null ? channel : this);
        oobInline = on;
    }

    public boolean getOOBInline() throws SocketException {
        asks();
        return oobInline;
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

    /** A hint the JDK keeps to itself: the run's network has no use for it. */
    public void setPerformancePreferences(int connectionTime, int latency, int bandwidth) {}

    /** A socket through a proxy: the run's network has none, so it is a plain socket. */
    public Socket(Proxy proxy) {}

    /** An implementation of the program's own: the run's network has none, so there is nothing to make a socket of. */
    protected Socket(SocketImpl impl) throws SocketException {
        nz.rd.determino.internal.sandbox.Rt.unsupported(
                "java.net.Socket with a SocketImpl of the program's own (not modelled)");
    }

    /** The JVM's one factory for socket implementations: not a thing of a run's, so refused by name. */
    public static void setSocketImplFactory(SocketImplFactory factory) throws IOException {
        nz.rd.determino.internal.sandbox.Rt.unsupported(
                "java.net.Socket.setSocketImplFactory (the JVM's own, once per JVM; not modelled per run)");
    }

    public Socket(InetAddress address, int port, InetAddress localAddr, int localPort) throws IOException {
        this(address, port);
    }

    public Socket(String host, int port, InetAddress localAddr, int localPort) throws IOException {
        this(host, port);
    }

    /** The legacy stream flag: a socket is a stream in the run's network either way. */
    public Socket(InetAddress host, int port, boolean stream) throws IOException {
        this(host, port);
    }

    public Socket(String host, int port, boolean stream) throws IOException {
        this(host, port);
    }
}
