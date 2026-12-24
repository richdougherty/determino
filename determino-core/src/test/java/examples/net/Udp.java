package examples.net;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.charset.StandardCharsets;
import nz.rd.determino.Guest;

/** UDP over the simulated network: datagrams, which may be lost, duplicated or reordered. */
public class Udp {
    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    /** A blocking DatagramSocket on 10.0.0.1:53 answers one datagram from 10.0.0.2. */
    public static String echo() throws Exception {
        Guest.setHost("10.0.0.1");
        DatagramSocket server = new DatagramSocket(53);
        Thread t = new Thread(() -> {
            try {
                DatagramPacket p = new DatagramPacket(new byte[100], 100);
                server.receive(p);
                String got = new String(p.getData(), 0, p.getLength(), StandardCharsets.UTF_8);
                byte[] reply = bytes(got.equals("ping") ? "pong" : "what?");
                server.send(new DatagramPacket(reply, reply.length, p.getSocketAddress()));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }, "server");
        t.setDaemon(true);
        t.start();
        Guest.setHost("10.0.0.2");
        try (DatagramSocket client = new DatagramSocket()) {
            client.setSoTimeout(1000);
            client.send(new DatagramPacket(bytes("ping"), 4, new InetSocketAddress("10.0.0.1", 53)));
            DatagramPacket p = new DatagramPacket(new byte[100], 100);
            client.receive(p);
            return new String(p.getData(), 0, p.getLength(), StandardCharsets.UTF_8) + " from "
                    + p.getAddress().getHostAddress() + ":" + p.getPort();
        }
    }

    /** A non-blocking DatagramChannel served from a Selector; the client connects and uses read/write. */
    public static String channels() throws Exception {
        Guest.setHost("10.0.0.1");
        DatagramChannel server = DatagramChannel.open().bind(new InetSocketAddress(7000));
        server.configureBlocking(false);
        Selector selector = Selector.open();
        server.register(selector, SelectionKey.OP_READ);
        Thread t = new Thread(() -> {
            try {
                ByteBuffer buf = ByteBuffer.allocate(100);
                while (selector.select() == 0) {}
                selector.selectedKeys().clear();
                java.net.SocketAddress from = server.receive(buf);
                buf.flip();
                server.send(ByteBuffer.wrap(bytes("echo " + StandardCharsets.UTF_8.decode(buf))), from);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }, "server");
        t.setDaemon(true);
        t.start();
        Guest.setHost("10.0.0.2");
        try (DatagramChannel client = DatagramChannel.open()) {
            client.connect(new InetSocketAddress("10.0.0.1", 7000));
            client.write(ByteBuffer.wrap(bytes("hi")));
            ByteBuffer buf = ByteBuffer.allocate(100);
            client.read(buf);
            buf.flip();
            return StandardCharsets.UTF_8.decode(buf) + " (connected " + client.isConnected() + ", socket port "
                    + client.socket().getLocalPort() + ")";
        }
    }

    /** Five numbered datagrams, received until 200 ms pass with none: what arrived, in arrival order. */
    public static String sequence() throws Exception {
        Guest.setHost("10.0.0.1");
        DatagramSocket server = new DatagramSocket(9000);
        server.setSoTimeout(200);
        Guest.setHost("10.0.0.2");
        Thread sender = new Thread(() -> {
            try (DatagramSocket client = new DatagramSocket()) {
                for (int i = 0; i < 5; i++) {
                    client.send(new DatagramPacket(bytes("" + i), 1, new InetSocketAddress("10.0.0.1", 9000)));
                }
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }, "sender");
        sender.start();
        StringBuilder sb = new StringBuilder();
        Guest.setHost("10.0.0.1");
        try {
            for (;;) {
                DatagramPacket p = new DatagramPacket(new byte[10], 10);
                server.receive(p);
                sb.append(sb.isEmpty() ? "" : ",").append(new String(p.getData(), 0, p.getLength(), StandardCharsets.UTF_8));
            }
        } catch (SocketTimeoutException e) {
            server.close();
            return sb.toString();
        }
    }

    /** Nothing is bound at the destination: the datagram is dropped, and the reply never comes. */
    public static String unbound() throws Exception {
        try (DatagramSocket client = new DatagramSocket()) {
            client.setSoTimeout(100);
            client.send(new DatagramPacket(bytes("x"), 1, new InetSocketAddress("localhost", 4444)));
            client.receive(new DatagramPacket(new byte[10], 10));
            return "got a reply";
        } catch (SocketTimeoutException e) {
            return "timed out";
        }
    }
}
