package determino.replace.javax.net;

import determino.replace.java.net.Socket;
import java.io.IOException;
import java.net.InetAddress;

/** The guest's {@code javax.net.SocketFactory} in the sandbox: its sockets are the sandbox's. */
public abstract class SocketFactory {
    private static final SocketFactory DEFAULT = new SocketFactory() {};

    protected SocketFactory() {}

    public static SocketFactory getDefault() {
        return DEFAULT;
    }

    public Socket createSocket() throws IOException {
        return new Socket();
    }

    public Socket createSocket(String host, int port) throws IOException {
        return new Socket(host, port);
    }

    public Socket createSocket(InetAddress host, int port) throws IOException {
        return new Socket(host, port);
    }

    public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
        return new Socket(host, port);
    }

    public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort)
            throws IOException {
        return new Socket(address, port);
    }
}
