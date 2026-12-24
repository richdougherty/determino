package examples.net;

import java.net.DatagramSocket;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.StandardSocketOptions;
import jdk.net.Sockets;

/** The JDK's older way to a socket's options, by {@code jdk.net.Sockets}, which Apache's HttpCore still asks. */
@SuppressWarnings("deprecation")
public final class OldSocketOptions {
    private OldSocketOptions() {}

    public static String run() throws Exception {
        String result = "";
        try (Socket socket = new Socket();
                ServerSocket server = new ServerSocket();
                DatagramSocket datagrams = new DatagramSocket(null)) {
            result += Sockets.supportedOptions(Socket.class).contains(StandardSocketOptions.TCP_NODELAY);
            result += " " + Sockets.supportedOptions(ServerSocket.class).contains(StandardSocketOptions.TCP_NODELAY);
            result += " " + Sockets.supportedOptions(DatagramSocket.class).contains(StandardSocketOptions.SO_SNDBUF);
            Sockets.setOption(socket, StandardSocketOptions.TCP_NODELAY, true);
            Sockets.setOption(server, StandardSocketOptions.SO_REUSEADDR, true);
            Sockets.setOption(datagrams, StandardSocketOptions.SO_REUSEADDR, true);
            result += " " + Sockets.getOption(socket, StandardSocketOptions.TCP_NODELAY) + socket.getTcpNoDelay();
            result += " " + Sockets.getOption(server, StandardSocketOptions.SO_REUSEADDR) + server.getReuseAddress();
            result += " " + Sockets.getOption(datagrams, StandardSocketOptions.SO_REUSEADDR);
        }
        try {
            Sockets.supportedOptions(String.class);
        } catch (IllegalArgumentException e) {
            result += " " + e.getMessage();
        }
        return result;
    }
}
