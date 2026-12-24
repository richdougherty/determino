package determino.replace.javax.net.ssl;

import java.io.IOException;
import java.net.InetAddress;
import java.util.List;
import java.util.function.BiFunction;
import javax.net.ssl.HandshakeCompletedListener;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSession;
import nz.rd.determino.internal.sandbox.SocketsRt;

/**
 * {@code javax.net.ssl.SSLSocket} as a kind of the sandbox's {@code java.net.Socket}. The sandbox doesn't run the
 * JDK's SSLSocket (TLS in the sandbox goes through {@code SSLEngine} over plain sockets), but code that holds either
 * an SSLSocket or a plain Socket in one variable (a cluster's peer connections, with optional SSL) must
 * still verify: there, SSLSocket has to be a subclass of the sandbox's Socket. The sockets the sandbox's factories make
 * ({@code SSLContext.getSocketFactory()}) are {@link OverEngine}: the JDK's {@code SSLEngine} over the sandbox's own
 * connection, so every byte of the handshake replays as the rest of a run does.
 */
public abstract class SSLSocket extends determino.replace.java.net.Socket {
    protected SSLSocket() {
        super();
    }

    protected SSLSocket(String host, int port) throws IOException {
        super(host, port);
    }

    protected SSLSocket(InetAddress address, int port) throws IOException {
        super(address, port);
    }

    protected SSLSocket(String host, int port, InetAddress clientAddress, int clientPort) throws IOException {
        super(host, port);
    }

    protected SSLSocket(InetAddress address, int port, InetAddress clientAddress, int clientPort) throws IOException {
        super(address, port);
    }

    public abstract String[] getSupportedCipherSuites();

    public abstract String[] getEnabledCipherSuites();

    public abstract void setEnabledCipherSuites(String[] suites);

    public abstract String[] getSupportedProtocols();

    public abstract String[] getEnabledProtocols();

    public abstract void setEnabledProtocols(String[] protocols);

    public abstract SSLSession getSession();

    public SSLSession getHandshakeSession() {
        throw new UnsupportedOperationException();
    }

    public abstract void addHandshakeCompletedListener(HandshakeCompletedListener listener);

    public abstract void removeHandshakeCompletedListener(HandshakeCompletedListener listener);

    public abstract void startHandshake() throws IOException;

    public abstract void setUseClientMode(boolean mode);

    public abstract boolean getUseClientMode();

    public abstract void setNeedClientAuth(boolean need);

    public abstract boolean getNeedClientAuth();

    public abstract void setWantClientAuth(boolean want);

    public abstract boolean getWantClientAuth();

    public abstract void setEnableSessionCreation(boolean flag);

    public abstract boolean getEnableSessionCreation();

    public SSLParameters getSSLParameters() {
        throw new UnsupportedOperationException();
    }

    public void setSSLParameters(SSLParameters params) {
        throw new UnsupportedOperationException();
    }

    public String getApplicationProtocol() {
        throw new UnsupportedOperationException();
    }

    public String getHandshakeApplicationProtocol() {
        throw new UnsupportedOperationException();
    }

    public void setHandshakeApplicationProtocolSelector(
            BiFunction<javax.net.ssl.SSLSocket, List<String>, String> selector) {
        throw new UnsupportedOperationException();
    }

    public BiFunction<javax.net.ssl.SSLSocket, List<String>, String> getHandshakeApplicationProtocolSelector() {
        throw new UnsupportedOperationException();
    }

    /**
     * TLS over one of the sandbox's connections: a blocking socket around the JDK's {@code SSLEngine}, as the JDK's own
     * SSLSocket is. The handshake happens at the first read, write, {@link #getSession} or {@link #startHandshake}.
     * Handshake-completed listeners are kept but not called (their event needs the JDK's own SSLSocket).
     */
    public static final class OverEngine extends SSLSocket {
        private static final java.nio.ByteBuffer EMPTY = java.nio.ByteBuffer.allocate(0);

        private final javax.net.ssl.SSLContext context;
        private final String peerHost;
        private final int peerPort;
        private boolean clientMode;
        private javax.net.ssl.SSLEngine engine;
        private determino.replace.java.net.Socket under;
        private boolean autoClose = true;
        private volatile boolean closed;
        private volatile boolean handshaken;
        private boolean inboundDone;
        /**
         * The JDK's SSLSocketImpl's locks: one thread's handshake at a time (a second waits for the first's), one
         * reader of the engine's input and its buffers, one writer of its output. Always taken in that order. Without
         * them two threads, one reading and one writing, interleave in the handshake and in the records, and the peer
         * sees a bad record (TlsSocketsTest.twoClientThreadsInOneHandshake, under random schedules).
         */
        private final Object handshakeLock = new Object(), readLock = new Object(), writeLock = new Object();

        /** One of the locks above, as the run's monitors have it (a JDK copy's): a host monitor would block for real. */
        private static void enter(Object lock) {
            nz.rd.determino.internal.sandbox.MonitorsRt.jdkEnter(lock);
        }

        private static void exit(Object lock) {
            nz.rd.determino.internal.sandbox.MonitorsRt.jdkExit(lock);
        }

        private java.nio.ByteBuffer netIn;
        private java.nio.ByteBuffer netOut;
        private java.nio.ByteBuffer appIn;
        private java.io.InputStream rawIn;
        private java.io.OutputStream rawOut;
        private java.io.InputStream tlsIn;
        private java.io.OutputStream tlsOut;
        private boolean needClientAuth;
        private boolean wantClientAuth;
        private boolean sessionCreation = true;
        private String[] protocols;
        private String[] suites;
        private javax.net.ssl.SSLParameters parameters;
        private final List<HandshakeCompletedListener> listeners = new java.util.ArrayList<>();

        /** Not connected yet, or (with {@code connect}) to {@code host}. */
        public OverEngine(javax.net.ssl.SSLContext context, String host, int port, boolean clientMode) {
            this.context = context;
            this.peerHost = host;
            this.peerPort = port;
            this.clientMode = clientMode;
        }

        /** Over a connection another socket has: client mode, or server mode if it had already read {@code consumed}. */
        public static OverEngine layered(
                javax.net.ssl.SSLContext context,
                determino.replace.java.net.Socket s,
                String host,
                int port,
                boolean autoClose,
                java.io.InputStream consumed)
                throws IOException {
            OverEngine t = new OverEngine(context, host, port, consumed == null);
            t.$determino$adopt(determino.replace.java.net.Socket.$determino$connection(s));
            t.under = s;
            t.autoClose = autoClose;
            if (consumed != null) {
                byte[] already = consumed.readAllBytes();
                t.buffers();
                t.netIn = enlarge(t.netIn, already.length);
                t.netIn.put(already);
            }
            return t;
        }

        /** Over a connection a listener accepted: server mode. */
        public static OverEngine accepted(javax.net.ssl.SSLContext context, determino.replace.java.net.Socket s) {
            OverEngine t = new OverEngine(context, null, -1, false);
            t.$determino$adopt(determino.replace.java.net.Socket.$determino$connection(s));
            return t;
        }

        /** The settings of the listener that accepted it, before anyone has it: no steps. */
        void inherit(
                boolean client,
                boolean need,
                boolean want,
                boolean sessions,
                String[] protocols,
                String[] suites,
                SSLParameters parameters) {
            this.clientMode = client;
            this.needClientAuth = need;
            this.wantClientAuth = want;
            this.sessionCreation = sessions;
            this.protocols = protocols == null ? null : protocols.clone();
            this.suites = suites == null ? null : suites.clone();
            this.parameters = parameters;
        }

        private javax.net.ssl.SSLEngine engine() {
            if (engine == null) {
                engine = peerHost != null && clientMode
                        ? context.createSSLEngine(peerHost, peerPort)
                        : context.createSSLEngine();
                engine.setUseClientMode(clientMode);
                if (parameters != null) {
                    engine.setSSLParameters(parameters);
                }
                if (!clientMode) {
                    if (needClientAuth) {
                        engine.setNeedClientAuth(true);
                    } else if (wantClientAuth) {
                        engine.setWantClientAuth(true);
                    }
                }
                if (protocols != null) {
                    engine.setEnabledProtocols(protocols);
                }
                if (suites != null) {
                    engine.setEnabledCipherSuites(suites);
                }
                engine.setEnableSessionCreation(sessionCreation);
            }
            return engine;
        }

        private void buffers() {
            if (netIn == null) {
                javax.net.ssl.SSLSession s = engine().getSession();
                netIn = java.nio.ByteBuffer.allocate(s.getPacketBufferSize());
                netOut = java.nio.ByteBuffer.allocate(s.getPacketBufferSize());
                appIn = java.nio.ByteBuffer.allocate(s.getApplicationBufferSize());
            }
        }

        private static java.nio.ByteBuffer enlarge(java.nio.ByteBuffer b, int more) {
            if (b.remaining() >= more) {
                return b;
            }
            java.nio.ByteBuffer bigger = java.nio.ByteBuffer.allocate(b.position() + Math.max(more, b.capacity()));
            b.flip();
            bigger.put(b);
            return bigger;
        }

        private void raw() throws IOException {
            if (rawIn == null) {
                rawIn = super.getInputStream();
                rawOut = super.getOutputStream();
            }
        }

        private void flush() throws IOException {
            netOut.flip();
            if (netOut.hasRemaining()) {
                rawOut.write(netOut.array(), netOut.position(), netOut.remaining());
            }
            netOut.clear();
        }

        private void tasks() {
            for (Runnable r; (r = engine.getDelegatedTask()) != null; ) {
                r.run();
            }
        }

        private javax.net.ssl.SSLEngineResult wrap(java.nio.ByteBuffer src) throws IOException {
            enter(writeLock);
            try {
                while (true) {
                    javax.net.ssl.SSLEngineResult r = engine.wrap(src, netOut);
                    if (r.getStatus() == javax.net.ssl.SSLEngineResult.Status.BUFFER_OVERFLOW) {
                        netOut = enlarge(netOut, engine.getSession().getPacketBufferSize());
                        continue;
                    }
                    flush();
                    return r;
                }
            } finally {
                exit(writeLock);
            }
        }

        /** One unwrap that made progress, reading from the connection as it needs; null at the end of the stream. */
        private javax.net.ssl.SSLEngineResult unwrap() throws IOException {
            enter(readLock);
            try {
                return unwrapLocked();
            } finally {
                exit(readLock);
            }
        }

        private javax.net.ssl.SSLEngineResult unwrapLocked() throws IOException {
            while (true) {
                netIn.flip();
                javax.net.ssl.SSLEngineResult r = engine.unwrap(netIn, appIn);
                netIn.compact();
                switch (r.getStatus()) {
                    case OK, CLOSED -> {
                        return r;
                    }
                    case BUFFER_OVERFLOW -> appIn =
                            enlarge(appIn, engine.getSession().getApplicationBufferSize());
                    case BUFFER_UNDERFLOW -> {
                        netIn = enlarge(
                                netIn, Math.max(1, engine.getSession().getPacketBufferSize() - netIn.position()));
                        int n = rawIn.read(netIn.array(), netIn.position(), netIn.remaining());
                        if (n < 0) {
                            inboundDone = true;
                            try {
                                engine.closeInbound();
                            } catch (javax.net.ssl.SSLException e) {
                                // The peer closed without a close_notify: the end of the stream, as the JDK's lets it
                                // be.
                            }
                            return null;
                        }
                        netIn.position(netIn.position() + n);
                    }
                }
            }
        }

        /** Whatever the engine asks for after a step: tasks, wraps, unwraps, until it asks for nothing. */
        private void serve(javax.net.ssl.SSLEngineResult.HandshakeStatus hs) throws IOException {
            while (true) {
                switch (hs) {
                    case NEED_TASK -> {
                        tasks();
                        hs = engine.getHandshakeStatus();
                    }
                    case NEED_WRAP -> hs = wrap(EMPTY).getHandshakeStatus();
                    case NEED_UNWRAP, NEED_UNWRAP_AGAIN -> {
                        javax.net.ssl.SSLEngineResult r = unwrap();
                        if (r == null) {
                            throw new javax.net.ssl.SSLHandshakeException("the connection closed during the handshake");
                        }
                        hs = r.getHandshakeStatus();
                    }
                    default -> {
                        return;
                    }
                }
            }
        }

        @Override
        public void startHandshake() throws IOException {
            if (closed) {
                throw new java.net.SocketException("Socket is closed");
            }
            if (handshaken) {
                return;
            }
            enter(handshakeLock);
            try {
                if (handshaken) {
                    return; // Another thread's handshake, which this one waited for.
                }
                raw();
                engine();
                buffers();
                engine.beginHandshake();
                serve(engine.getHandshakeStatus());
                handshaken = true;
            } finally {
                exit(handshakeLock);
            }
        }

        @Override
        public java.io.InputStream getInputStream() throws IOException {
            if (tlsIn == null) {
                raw();
                tlsIn = new java.io.InputStream() {
                    @Override
                    public int read() throws IOException {
                        byte[] one = new byte[1];
                        int n = read(one, 0, 1);
                        return n < 0 ? -1 : one[0] & 0xff;
                    }

                    @Override
                    public int read(byte[] b, int off, int len) throws IOException {
                        java.util.Objects.checkFromIndexSize(off, len, b.length);
                        if (len == 0) {
                            return 0;
                        }
                        startHandshake();
                        enter(readLock);
                        try {
                            while (appIn.position() == 0) {
                                if (inboundDone) {
                                    return -1;
                                }
                                javax.net.ssl.SSLEngineResult r = unwrap();
                                if (r == null
                                        || r.getStatus() == javax.net.ssl.SSLEngineResult.Status.CLOSED
                                                && appIn.position() == 0) {
                                    inboundDone = true;
                                    return -1;
                                }
                                serve(r.getHandshakeStatus()); // A ticket, a key update: the engine's, not the
                                // program's.
                            }
                            appIn.flip();
                            int n = Math.min(len, appIn.remaining());
                            appIn.get(b, off, n);
                            appIn.compact();
                            return n;
                        } finally {
                            exit(readLock);
                        }
                    }

                    @Override
                    public int available() {
                        return appIn == null ? 0 : appIn.position();
                    }

                    @Override
                    public void close() throws IOException {
                        OverEngine.this.close();
                    }
                };
            }
            return tlsIn;
        }

        @Override
        public java.io.OutputStream getOutputStream() throws IOException {
            if (tlsOut == null) {
                raw();
                tlsOut = new java.io.OutputStream() {
                    @Override
                    public void write(int b) throws IOException {
                        write(new byte[] {(byte) b}, 0, 1);
                    }

                    @Override
                    public void write(byte[] b, int off, int len) throws IOException {
                        java.util.Objects.checkFromIndexSize(off, len, b.length);
                        startHandshake();
                        java.nio.ByteBuffer src = java.nio.ByteBuffer.wrap(b, off, len);
                        enter(writeLock); // One write's records together, as the JDK's.
                        try {
                            while (src.hasRemaining()) {
                                javax.net.ssl.SSLEngineResult r = wrap(src);
                                if (r.getStatus() == javax.net.ssl.SSLEngineResult.Status.CLOSED) {
                                    throw new java.net.SocketException("Socket is closed");
                                }
                            }
                        } finally {
                            exit(writeLock);
                        }
                    }

                    @Override
                    public void close() throws IOException {
                        OverEngine.this.close();
                    }
                };
            }
            return tlsOut;
        }

        @Override
        public void close() throws IOException {
            if (!closed) {
                SocketsRt.sets(this);
            }
            if (closed) {
                return;
            }
            closed = true;
            if (engine != null && handshaken) {
                engine.closeOutbound();
                try {
                    while (!engine.isOutboundDone()) {
                        wrap(EMPTY); // The close_notify.
                    }
                } catch (IOException e) {
                    // The connection went first: nothing to tell the peer.
                }
            }
            if (under == null) {
                super.close();
            } else if (autoClose) {
                under.close();
            }
        }

        @Override
        public boolean isClosed() {
            SocketsRt.asks(this);
            return closed;
        }

        @Override
        protected boolean $determino$shut() {
            return closed;
        }

        @Override
        public SSLSession getSession() {
            try {
                startHandshake();
            } catch (IOException e) {
                // As the JDK's: a session that isn't valid, rather than the failure.
            }
            return engine().getSession();
        }

        @Override
        public SSLSession getHandshakeSession() {
            return handshaken ? null : engine().getHandshakeSession();
        }

        @Override
        public String[] getSupportedCipherSuites() {
            return engine().getSupportedCipherSuites();
        }

        @Override
        public String[] getEnabledCipherSuites() {
            SocketsRt.asks(this);
            return engine().getEnabledCipherSuites();
        }

        @Override
        public void setEnabledCipherSuites(String[] s) {
            SocketsRt.sets(this);
            suites = s.clone();
            if (engine != null) {
                engine.setEnabledCipherSuites(s);
            }
        }

        @Override
        public String[] getSupportedProtocols() {
            return engine().getSupportedProtocols();
        }

        @Override
        public String[] getEnabledProtocols() {
            SocketsRt.asks(this);
            return engine().getEnabledProtocols();
        }

        @Override
        public void setEnabledProtocols(String[] p) {
            SocketsRt.sets(this);
            protocols = p.clone();
            if (engine != null) {
                engine.setEnabledProtocols(p);
            }
        }

        @Override
        public void addHandshakeCompletedListener(HandshakeCompletedListener listener) {
            listeners.add(listener);
        }

        @Override
        public void removeHandshakeCompletedListener(HandshakeCompletedListener listener) {
            listeners.remove(listener);
        }

        @Override
        public void setUseClientMode(boolean mode) {
            SocketsRt.sets(this);
            if (handshaken) {
                throw new IllegalArgumentException("the handshake has begun");
            }
            clientMode = mode;
            if (engine != null) {
                engine.setUseClientMode(mode);
            }
        }

        @Override
        public boolean getUseClientMode() {
            SocketsRt.asks(this);
            return clientMode;
        }

        @Override
        public void setNeedClientAuth(boolean need) {
            SocketsRt.sets(this);
            needClientAuth = need;
            wantClientAuth = false;
            if (engine != null) {
                engine.setNeedClientAuth(need);
            }
        }

        @Override
        public boolean getNeedClientAuth() {
            SocketsRt.asks(this);
            return needClientAuth;
        }

        @Override
        public void setWantClientAuth(boolean want) {
            SocketsRt.sets(this);
            wantClientAuth = want;
            needClientAuth = false;
            if (engine != null) {
                engine.setWantClientAuth(want);
            }
        }

        @Override
        public boolean getWantClientAuth() {
            SocketsRt.asks(this);
            return wantClientAuth;
        }

        @Override
        public void setEnableSessionCreation(boolean flag) {
            SocketsRt.sets(this);
            sessionCreation = flag;
            if (engine != null) {
                engine.setEnableSessionCreation(flag);
            }
        }

        @Override
        public boolean getEnableSessionCreation() {
            SocketsRt.asks(this);
            return sessionCreation;
        }

        @Override
        public javax.net.ssl.SSLParameters getSSLParameters() {
            SocketsRt.asks(this);
            return engine().getSSLParameters();
        }

        @Override
        public void setSSLParameters(javax.net.ssl.SSLParameters p) {
            SocketsRt.sets(this);
            parameters = p;
            if (engine != null) {
                engine.setSSLParameters(p);
            }
        }

        @Override
        public String getApplicationProtocol() {
            return engine().getApplicationProtocol();
        }

        @Override
        public String getHandshakeApplicationProtocol() {
            return engine().getHandshakeApplicationProtocol();
        }

        @Override
        public String toString() {
            return "SSLSocket[" + super.toString() + (clientMode ? ", client" : ", server") + "]";
        }
    }
}
