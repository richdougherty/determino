package determino.replace.javax.net.ssl;

import determino.replace.java.net.ServerSocket;
import java.io.IOException;
import java.net.InetAddress;
import javax.net.ssl.SSLContext;

/**
 * The guest's {@code javax.net.ssl.SSLServerSocketFactory} in the sandbox: listeners whose accepted
 * sockets are TLS over the sandbox's connections, as {@link SSLSocketFactory}'s are.
 */
public abstract class SSLServerSocketFactory extends determino.replace.javax.net.ServerSocketFactory {
    protected SSLServerSocketFactory() {}

    public static determino.replace.javax.net.ServerSocketFactory getDefault() {
        try {
            return $determino$of(nz.rd.determino.internal.sandbox.JvmGlobals.sslContext_getDefault());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Not the JDK's: {@code SSLContext.getServerSocketFactory()}, which the rewriter sends here. */
    public static SSLServerSocketFactory $determino$of(SSLContext context) {
        return new SSLServerSocketFactory() {
            @Override
            public String[] getDefaultCipherSuites() {
                return context.getDefaultSSLParameters().getCipherSuites();
            }

            @Override
            public String[] getSupportedCipherSuites() {
                return context.getSupportedSSLParameters().getCipherSuites();
            }

            @Override
            public ServerSocket createServerSocket() throws IOException {
                return new SSLServerSocket.OverEngine(context);
            }

            @Override
            public ServerSocket createServerSocket(int port) throws IOException {
                SSLServerSocket.OverEngine s = new SSLServerSocket.OverEngine(context);
                s.bind(new java.net.InetSocketAddress(port));
                return s;
            }

            @Override
            public ServerSocket createServerSocket(int port, int backlog) throws IOException {
                return createServerSocket(port);
            }

            @Override
            public ServerSocket createServerSocket(int port, int backlog, InetAddress ifAddress) throws IOException {
                SSLServerSocket.OverEngine s = new SSLServerSocket.OverEngine(context);
                s.bind(new java.net.InetSocketAddress(ifAddress, port), backlog);
                return s;
            }
        };
    }

    public abstract String[] getDefaultCipherSuites();

    public abstract String[] getSupportedCipherSuites();
}
