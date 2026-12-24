package examples.net;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.channels.DatagramChannel;

/** What the JDK's datagram sockets do that is easily got wrong. */
public final class Datagrams {
    private Datagrams() {}

    private interface Io {
        void run() throws Exception;
    }

    private static String refused(Io io) {
        try {
            io.run();
            return "ok ";
        } catch (Exception e) {
            return e.getClass().getSimpleName() + " ";
        }
    }

    private static InetAddress here() throws Exception {
        return InetAddress.getByName("localhost");
    }

    private static DatagramPacket hello(int port) throws Exception {
        return new DatagramPacket("hello".getBytes(), 5, here(), port);
    }

    /** A packet takes no more than the length it was given, however long its array, each time it is used. */
    public static String packetLength() throws Exception {
        try (DatagramSocket to = new DatagramSocket(0, here());
                DatagramSocket from = new DatagramSocket(0, here())) {
            DatagramPacket p = new DatagramPacket(new byte[10], 3);
            StringBuilder b = new StringBuilder();
            from.send(new DatagramPacket(new byte[1], 1, here(), to.getLocalPort()));
            to.receive(p);
            b.append(p.getLength());
            from.send(hello(to.getLocalPort()));
            to.receive(p);
            return b.append(' ').append(new String(p.getData(), 0, p.getLength())).toString();
        }
    }

    /** A datagram from elsewhere doesn't wake a connected socket's receive, nor put its timeout off. */
    public static String connectedReceive() throws Exception {
        try (DatagramSocket to = new DatagramSocket(0, here());
                DatagramSocket other = new DatagramSocket(0, here())) {
            to.connect(new InetSocketAddress(here(), 9));
            to.setSoTimeout(100);
            Thread t = new Thread(() -> refused(() -> {
                Thread.sleep(50);
                other.send(hello(to.getLocalPort()));
            }));
            t.start();
            long start = System.nanoTime();
            String r = refused(() -> to.receive(new DatagramPacket(new byte[5], 5)));
            long ms = (System.nanoTime() - start) / 1_000_000;
            t.join();
            return r + ms;
        }
    }

    /** The socket of a channel that isn't bound isn't either; whichever is bound, both are. */
    public static String unboundChannelsSocket() throws Exception {
        StringBuilder b = new StringBuilder();
        try (DatagramChannel c = DatagramChannel.open();
                DatagramChannel d = DatagramChannel.open()) {
            DatagramSocket view = c.socket();
            view.setReceiveBufferSize(1000);
            b.append(view.isBound()).append(' ').append(view.getLocalPort()).append(' ').append(c.getLocalAddress()).append(' ');
            b.append(refused(() -> c.bind(new InetSocketAddress(here(), 0))));
            b.append(view.isBound()).append(' ').append(view.getLocalPort() == ((InetSocketAddress) c.getLocalAddress()).getPort()).append(' ');
            b.append(refused(() -> view.bind(new InetSocketAddress(here(), 0))));
            d.socket().bind(new InetSocketAddress(here(), 0));
            b.append(d.getLocalAddress() != null).append(' ');
            b.append(refused(() -> d.bind(null)));
        }
        return b.toString().strip();
    }

    public static String states() throws Exception {
        DatagramChannel c = DatagramChannel.open().bind(new InetSocketAddress(here(), 0));
        DatagramSocket view = c.socket();
        StringBuilder b = new StringBuilder();
        c.connect(new InetSocketAddress(here(), 9));
        b.append(view.getPort()).append(' ');
        b.append(refused(() -> c.connect(new InetSocketAddress(here(), 10))));
        b.append(refused(() -> view.send(hello(10))));
        c.configureBlocking(false);
        b.append(refused(() -> view.receive(hello(9))));
        c.close();
        b.append(view.isClosed()).append(' ').append(view.getLocalPort()).append(' ').append(view.getLocalAddress());
        DatagramSocket unbound = new DatagramSocket(null);
        b.append(' ').append(unbound.getLocalPort()).append(' ');
        unbound.send(hello(9));
        return b.append(unbound.isBound()).toString();
    }
}
