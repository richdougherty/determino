package determino.replace.javax.net;

import determino.replace.java.net.ServerSocket;
import java.io.IOException;
import java.net.InetAddress;

/** The guest's {@code javax.net.ServerSocketFactory} in the sandbox. */
public abstract class ServerSocketFactory {
    private static final ServerSocketFactory DEFAULT = new ServerSocketFactory() {};

    protected ServerSocketFactory() {}

    public static ServerSocketFactory getDefault() {
        return DEFAULT;
    }

    public ServerSocket createServerSocket() throws IOException {
        return new ServerSocket();
    }

    public ServerSocket createServerSocket(int port) throws IOException {
        return new ServerSocket(port);
    }

    public ServerSocket createServerSocket(int port, int backlog) throws IOException {
        return new ServerSocket(port, backlog);
    }

    public ServerSocket createServerSocket(int port, int backlog, InetAddress ifAddress) throws IOException {
        return new ServerSocket(port, backlog, ifAddress);
    }
}
