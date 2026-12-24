package examples.jdk;

import java.net.DatagramSocket;
import java.net.DatagramSocketImpl;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketImpl;

/** A socket made over an implementation of the program's own, which the run's network has no place for. */
public final class SocketImpls {
    private SocketImpls() {}

    static final class OwnSocket extends Socket {
        OwnSocket() throws SocketException {
            super((SocketImpl) null);
        }
    }

    static final class OwnServerSocket extends ServerSocket {
        OwnServerSocket() throws java.io.IOException {
            super((SocketImpl) null);
        }
    }

    static final class OwnDatagramSocket extends DatagramSocket {
        OwnDatagramSocket() {
            super((DatagramSocketImpl) null);
        }
    }

    public static void main(String[] args) throws Exception {
        switch (args[0]) {
            case "socket" -> new OwnSocket();
            case "server" -> new OwnServerSocket();
            case "datagram" -> new OwnDatagramSocket();
            case "factory" -> Socket.setSocketImplFactory(null);
            default -> throw new IllegalArgumentException(args[0]);
        }
        System.out.println("made");
    }
}
