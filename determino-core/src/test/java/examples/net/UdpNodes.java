package examples.net;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import nz.rd.determino.Guest;

/** UDP between nodes: an echo, a numbered sequence, a datagram to nobody. */
public final class UdpNodes {
    private UdpNodes() {}

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    /** Answers each datagram: "pong" to "ping". */
    public static void echo() throws Exception {
        DatagramSocket server = new DatagramSocket(53);
        Guest.send("harness", "bound");
        while (true) {
            DatagramPacket p = new DatagramPacket(new byte[100], 100);
            server.receive(p);
            String got = new String(p.getData(), 0, p.getLength(), StandardCharsets.UTF_8);
            byte[] reply = bytes(got.equals("ping") ? "pong" : "what?");
            server.send(new DatagramPacket(reply, reply.length, p.getSocketAddress()));
        }
    }

    /** Receives until 200 ms pass with nothing: what arrived, in arrival order, to the harness. */
    public static void collect() throws Exception {
        DatagramSocket server = new DatagramSocket(9000);
        server.setSoTimeout(200);
        Guest.send("harness", "bound");
        StringBuilder sb = new StringBuilder();
        try {
            for (;;) {
                DatagramPacket p = new DatagramPacket(new byte[10], 10);
                server.receive(p);
                sb.append(sb.isEmpty() ? "" : ",").append(new String(p.getData(), 0, p.getLength(), StandardCharsets.UTF_8));
            }
        } catch (SocketTimeoutException e) {
            Guest.send("harness", sb.toString());
        }
    }

    public static void client(String server, String what) throws Exception {
        String result;
        try (DatagramSocket client = new DatagramSocket()) {
            client.setSoTimeout(1000);
            switch (what) {
                case "ping" -> {
                    client.send(new DatagramPacket(bytes("ping"), 4, new InetSocketAddress(server, 53)));
                    DatagramPacket p = new DatagramPacket(new byte[100], 100);
                    client.receive(p);
                    result = new String(p.getData(), 0, p.getLength(), StandardCharsets.UTF_8) + " from " + p.getAddress().getHostName() + ":" + p.getPort();
                }
                case "sequence" -> {
                    for (int i = 0; i < 5; i++) {
                        client.send(new DatagramPacket(bytes("" + i), 1, new InetSocketAddress(server, 9000)));
                    }
                    result = "sent";
                }
                case "nobody" -> {
                    client.setSoTimeout(100);
                    client.send(new DatagramPacket(bytes("x"), 1, new InetSocketAddress(server, 4444)));
                    try {
                        client.receive(new DatagramPacket(new byte[10], 10));
                        result = "got a reply";
                    } catch (SocketTimeoutException e) {
                        result = "timed out";
                    }
                }
                default -> result = "?";
            }
        }
        Guest.send("harness", result);
    }

    /** As {@link #echo}, on a non-blocking {@code DatagramChannel} under a selector. */
    public static void selectorEcho() throws Exception {
        java.nio.channels.DatagramChannel ch = java.nio.channels.DatagramChannel.open();
        ch.bind(new InetSocketAddress(53));
        ch.configureBlocking(false);
        java.nio.channels.Selector sel = java.nio.channels.Selector.open();
        ch.register(sel, java.nio.channels.SelectionKey.OP_READ);
        Guest.send("harness", "bound");
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(100);
        while (true) {
            sel.select();
            sel.selectedKeys().clear();
            java.net.SocketAddress from;
            while ((from = ch.receive(b.clear())) != null) {
                String got = new String(b.array(), 0, b.position(), StandardCharsets.UTF_8);
                ch.send(java.nio.ByteBuffer.wrap(bytes(got.equals("ping") ? "pong" : "what?")), from);
            }
        }
    }

    /** Pings over a connected, blocking {@code DatagramChannel} and reports the answer. */
    public static void channelClient(String server) throws Exception {
        try (java.nio.channels.DatagramChannel ch = java.nio.channels.DatagramChannel.open()) {
            ch.connect(new InetSocketAddress(server, 53));
            ch.write(java.nio.ByteBuffer.wrap(bytes("ping")));
            java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(100);
            int n = ch.read(b);
            Guest.send("harness", new String(b.array(), 0, n, StandardCharsets.UTF_8) + " from " + ch.getRemoteAddress());
        }
    }
}
