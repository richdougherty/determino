package determino.replace.javax.net.ssl;

import determino.replace.java.net.Socket;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import javax.net.ssl.SSLContext;

/**
 * The guest's {@code javax.net.ssl.SSLSocketFactory} in the sandbox: its sockets are TLS over the
 * sandbox's own connections, each an {@code SSLEngine} of the context that made the factory
 * ({@code SSLContext.getSocketFactory()}); for {@link #getDefault}, the run's own default context.
 */
public abstract class SSLSocketFactory extends determino.replace.javax.net.SocketFactory {
    protected SSLSocketFactory() {}

    public static determino.replace.javax.net.SocketFactory getDefault() {
        try {
            return $determino$of(nz.rd.determino.internal.sandbox.JvmGlobals.sslContext_getDefault());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Not the JDK's: {@code SSLContext.getSocketFactory()}, which the rewriter sends here. */
    public static SSLSocketFactory $determino$of(SSLContext context) {
        return new SSLSocketFactory() {
            @Override
            public String[] getDefaultCipherSuites() {
                return context.getDefaultSSLParameters().getCipherSuites();
            }

            @Override
            public String[] getSupportedCipherSuites() {
                return context.getSupportedSSLParameters().getCipherSuites();
            }

            @Override
            public Socket createSocket() {
                return new SSLSocket.OverEngine(context, null, -1, true);
            }

            @Override
            public Socket createSocket(String host, int port) throws IOException {
                SSLSocket.OverEngine s = new SSLSocket.OverEngine(context, host, port, true);
                s.connect(
                        new java.net.InetSocketAddress(nz.rd.determino.internal.sandbox.SocketsRt.address(host), port));
                return s;
            }

            @Override
            public Socket createSocket(InetAddress host, int port) throws IOException {
                SSLSocket.OverEngine s = new SSLSocket.OverEngine(
                        context, nz.rd.determino.internal.sandbox.SocketsRt.hostOf(host), port, true);
                s.connect(new java.net.InetSocketAddress(host, port));
                return s;
            }

            @Override
            public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
                return createSocket(host, port);
            }

            @Override
            public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort)
                    throws IOException {
                return createSocket(address, port);
            }

            @Override
            public Socket createSocket(Socket s, String host, int port, boolean autoClose) throws IOException {
                return SSLSocket.OverEngine.layered(context, s, host, port, autoClose, null);
            }

            @Override
            public Socket createSocket(Socket s, InputStream consumed, boolean autoClose) throws IOException {
                return SSLSocket.OverEngine.layered(context, s, null, -1, autoClose, consumed);
            }
        };
    }

    public abstract String[] getDefaultCipherSuites();

    public abstract String[] getSupportedCipherSuites();

    public abstract Socket createSocket(Socket s, String host, int port, boolean autoClose) throws IOException;

    public Socket createSocket(Socket s, InputStream consumed, boolean autoClose) throws IOException {
        throw new UnsupportedOperationException();
    }
}
