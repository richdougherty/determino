package examples.jdk;

import java.net.SocketOption;
import java.net.StandardSocketOptions;
import java.nio.channels.DatagramChannel;
import java.nio.channels.NetworkChannel;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.TreeMap;

/**
 * Each socket channel's options, as the JDK's channels give them: the options supported, each one's value never set,
 * and setting it back to that value. Printed the same on a JVM (Linux) and in a run, except the buffer sizes, which
 * are a host's (not printed), and {@code SO_OOBINLINE}, the JDK's internal option that a program can't name.
 */
public final class ChannelOptionTable {
    private ChannelOptionTable() {}

    public static void main(String[] args) throws Exception {
        try (SocketChannel s = SocketChannel.open()) {
            print("socket", s);
        }
        try (ServerSocketChannel s = ServerSocketChannel.open()) {
            print("server", s);
        }
        try (DatagramChannel s = DatagramChannel.open()) {
            print("datagram", s);
        }
    }

    @SuppressWarnings("unchecked")
    private static void print(String kind, NetworkChannel c) throws Exception {
        TreeMap<String, Object> shown = new TreeMap<>();
        for (SocketOption<?> o : c.supportedOptions()) {
            if (o.name().equals("SO_OOBINLINE")) {
                continue;
            }
            Object v = c.getOption(o);
            boolean buffer = o == StandardSocketOptions.SO_RCVBUF || o == StandardSocketOptions.SO_SNDBUF;
            if (!o.name().equals("SO_INCOMING_NAPI_ID") && v != null) {
                c.setOption((SocketOption<Object>) o, v); // Read-only: SO_INCOMING_NAPI_ID.
            }
            shown.put(o.name(), buffer ? "(host's)" : v);
        }
        System.out.println(kind + " " + shown);
    }
}
