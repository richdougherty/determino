package determino.replace.javax.net.ssl;

import java.io.IOException;
import java.net.InetAddress;
import javax.net.ssl.SSLParameters;
import nz.rd.determino.internal.sandbox.SocketsRt;

/**
 * {@code javax.net.ssl.SSLServerSocket} as a kind of the sandbox's {@code java.net.ServerSocket}, for the same reason
 * as {@link SSLSocket}: code holding either in one variable must verify. The sandbox's factories make
 * {@link OverEngine}s, whose accepted sockets are {@link SSLSocket.OverEngine}s in server mode.
 */
public abstract class SSLServerSocket extends determino.replace.java.net.ServerSocket {
    protected SSLServerSocket() throws IOException {
        super();
    }

    protected SSLServerSocket(int port) throws IOException {
        super(port);
    }

    protected SSLServerSocket(int port, int backlog) throws IOException {
        super(port, backlog);
    }

    protected SSLServerSocket(int port, int backlog, InetAddress address) throws IOException {
        this(port, backlog);
    }

    public abstract String[] getEnabledCipherSuites();

    public abstract void setEnabledCipherSuites(String[] suites);

    public abstract String[] getSupportedCipherSuites();

    public abstract String[] getSupportedProtocols();

    public abstract String[] getEnabledProtocols();

    public abstract void setEnabledProtocols(String[] protocols);

    public abstract void setNeedClientAuth(boolean need);

    public abstract boolean getNeedClientAuth();

    public abstract void setWantClientAuth(boolean want);

    public abstract boolean getWantClientAuth();

    public abstract void setUseClientMode(boolean mode);

    public abstract boolean getUseClientMode();

    public abstract void setEnableSessionCreation(boolean flag);

    public abstract boolean getEnableSessionCreation();

    public SSLParameters getSSLParameters() {
        throw new UnsupportedOperationException();
    }

    public void setSSLParameters(SSLParameters params) {
        throw new UnsupportedOperationException();
    }

    /** A listener whose accepted connections are TLS, each an {@code SSLEngine} of one context. */
    public static final class OverEngine extends SSLServerSocket {
        private final javax.net.ssl.SSLContext context;
        private boolean clientMode;
        private boolean needClientAuth;
        private boolean wantClientAuth;
        private boolean sessionCreation = true;
        private String[] protocols;
        private String[] suites;
        private SSLParameters parameters;

        public OverEngine(javax.net.ssl.SSLContext context) throws IOException {
            super();
            this.context = context;
        }

        @Override
        public determino.replace.java.net.Socket accept() throws IOException {
            determino.replace.java.net.Socket plain = super.accept();
            SSLSocket.OverEngine s = SSLSocket.OverEngine.accepted(context, plain);
            s.inherit(clientMode, needClientAuth, wantClientAuth, sessionCreation, protocols, suites, parameters);
            return s;
        }

        private javax.net.ssl.SSLEngine probe() {
            javax.net.ssl.SSLEngine e = context.createSSLEngine();
            e.setUseClientMode(clientMode);
            if (protocols != null) {
                e.setEnabledProtocols(protocols);
            }
            if (suites != null) {
                e.setEnabledCipherSuites(suites);
            }
            return e;
        }

        @Override
        public String[] getEnabledCipherSuites() {
            SocketsRt.asks(this);
            return probe().getEnabledCipherSuites();
        }

        @Override
        public void setEnabledCipherSuites(String[] s) {
            SocketsRt.sets(this);
            suites = s.clone();
        }

        @Override
        public String[] getSupportedCipherSuites() {
            return probe().getSupportedCipherSuites();
        }

        @Override
        public String[] getSupportedProtocols() {
            return probe().getSupportedProtocols();
        }

        @Override
        public String[] getEnabledProtocols() {
            SocketsRt.asks(this);
            return probe().getEnabledProtocols();
        }

        @Override
        public void setEnabledProtocols(String[] p) {
            SocketsRt.sets(this);
            protocols = p.clone();
        }

        @Override
        public void setNeedClientAuth(boolean need) {
            SocketsRt.sets(this);
            needClientAuth = need;
            wantClientAuth = false;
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
        }

        @Override
        public boolean getWantClientAuth() {
            SocketsRt.asks(this);
            return wantClientAuth;
        }

        @Override
        public void setUseClientMode(boolean mode) {
            SocketsRt.sets(this);
            clientMode = mode;
        }

        @Override
        public boolean getUseClientMode() {
            SocketsRt.asks(this);
            return clientMode;
        }

        @Override
        public void setEnableSessionCreation(boolean flag) {
            SocketsRt.sets(this);
            sessionCreation = flag;
        }

        @Override
        public boolean getEnableSessionCreation() {
            SocketsRt.asks(this);
            return sessionCreation;
        }

        @Override
        public SSLParameters getSSLParameters() {
            SocketsRt.asks(this);
            return parameters != null ? parameters : probe().getSSLParameters();
        }

        @Override
        public void setSSLParameters(SSLParameters p) {
            SocketsRt.sets(this);
            parameters = p;
        }
    }
}
