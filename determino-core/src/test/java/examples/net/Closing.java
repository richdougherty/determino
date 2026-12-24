package examples.net;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;

/** Listeners that close, ports the system gives out, and a receive with a timeout. */
public final class Closing {
    private Closing() {}

    /** A client whose connection the server never accepted, when the server's socket closes. */
    public static String unaccepted() throws Exception {
        ServerSocket server = new ServerSocket(0);
        try (Socket client = new Socket("localhost", server.getLocalPort())) {
            Thread closer = new Thread(() -> {
                try {
                    server.close();
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            });
            closer.start();
            return "read " + client.getInputStream().read();
        } catch (IOException e) {
            return e.getMessage();
        }
    }

    /** Opens and closes more sockets than there are ports to give out, one held all along: its port isn't given again. */
    public static String manyPorts() throws Exception {
        try (ServerSocket held = new ServerSocket(0)) {
            int most = 0;
            int least = Integer.MAX_VALUE;
            for (int i = 0; i < 16_400; i++) {
                try (ServerSocket s = new ServerSocket(0)) {
                    most = Math.max(most, s.getLocalPort());
                    least = Math.min(least, s.getLocalPort());
                }
            }
            return held.getLocalPort() + " held, then " + least + " to " + most;
        }
    }

    /** Which of two threads gets which port. */
    public static String twoPorts() throws Exception {
        int[] ports = new int[2];
        Thread[] threads = new Thread[2];
        for (int i = 0; i < 2; i++) {
            int at = i;
            threads[i] = new Thread(() -> {
                try (ServerSocket s = new ServerSocket(0)) {
                    ports[at] = s.getLocalPort();
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            });
            threads[i].start();
        }
        for (Thread t : threads) {
            t.join();
        }
        return ports[0] < ports[1] ? "in order" : "the other way round";
    }

    /** A receive that gives up after 10 ms, against another thread that sleeps as long and then sends. */
    public static String receiveOrTimeout() throws Exception {
        try (DatagramSocket to = new DatagramSocket(0);
                DatagramSocket from = new DatagramSocket(0)) {
            to.setSoTimeout(10);
            int port = to.getLocalPort();
            Thread sender = new Thread(() -> {
                try {
                    Thread.sleep(10);
                    from.send(new DatagramPacket(new byte[1], 1, InetAddress.getLoopbackAddress(), port));
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            sender.start();
            String got;
            try {
                to.receive(new DatagramPacket(new byte[1], 1));
                got = "received";
            } catch (SocketTimeoutException e) {
                got = "timed out";
            }
            sender.join();
            return got;
        }
    }

    /** A socket whose connect failed, tried again, as a retry loop with its socket made outside the loop does. */
    public static String connectAgain() throws Exception {
        try (ServerSocket server = new ServerSocket(0);
                Socket s = new Socket()) {
            StringBuilder out = new StringBuilder();
            for (int port : new int[] {9, server.getLocalPort()}) {
                try {
                    s.connect(new InetSocketAddress("127.0.0.1", port));
                    out.append("connected ");
                } catch (IOException e) {
                    out.append(e.getClass().getSimpleName()).append(' ');
                }
            }
            return out.append(s.isClosed()).toString();
        }
    }

    /** Hosts with names one apart, and names that are no host's. */
    public static String addresses() throws Exception {
        for (int i = 0; i < 9; i++) {
            if (InetAddress.getByName("node" + i).equals(InetAddress.getByName("node" + (i + 1)))) {
                return "node" + i + " has the address of node" + (i + 1);
            }
        }
        StringBuilder out = new StringBuilder(InetAddress.getByName("10.1").getHostAddress());
        for (String name : new String[] {"db:5432", "999.1.1.1", "1..2", "1.2.3.4.5", "4294967296"}) {
            try {
                out.append(' ').append(InetAddress.getByName(name));
            } catch (java.net.UnknownHostException e) {
                out.append(new InetSocketAddress(name, 1).isUnresolved() ? "unknown" : "resolved");
            }
        }
        return out.toString();
    }

    /** A connect with no timeout across a cut that heals after 100 ms. */
    public static String connectAcrossACut() throws Exception {
        Thread b = new Thread(() -> {
            nz.rd.determino.Guest.setHost("b");
            try {
                new ServerSocket(7000);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        });
        b.start();
        b.join();
        nz.rd.determino.Guest.cut("localhost", "b", java.time.Duration.ofMillis(100));
        long from = System.nanoTime();
        try (Socket s = new Socket("b", 7000)) {
            return "connected after " + (System.nanoTime() - from) / 1_000_000 + " ms";
        }
    }
}
