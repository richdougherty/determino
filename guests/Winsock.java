import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.channels.*;

/** What Windows does otherwise with TCP and UDP than Linux: ends, resets, full queues. One thread, but where a writer has
 * to wait. */
public class Winsock {
    static final InetAddress HERE = InetAddress.getLoopbackAddress();
    static Socket a, b;

    interface Act {
        Object go() throws Exception;
    }

    static String said(Act act) {
        try {
            return String.valueOf(act.go());
        } catch (Exception e) {
            return e.getMessage() == null ? e.toString() : e.getMessage();
        }
    }

    static void both() throws Exception {
        try (ServerSocket s = new ServerSocket(0, 5, HERE)) {
            a = new Socket(HERE, s.getLocalPort());
            b = s.accept();
        }
        a.setTcpNoDelay(true);
    }

    static String all(Socket s) {
        long n = 0;
        byte[] to = new byte[65_536];
        try {
            for (int one; (one = s.getInputStream().read(to)) >= 0; ) {
                n += one;
            }
            return n + ", then the end";
        } catch (IOException e) {
            return n + ", then " + e.getMessage();
        }
    }

    static String write(Socket s) {
        return said(() -> {
            s.getOutputStream().write(1);
            return "ok";
        });
    }

    static void rests() throws Exception {
        Thread.sleep(300);
    }

    static void closes(int bytes, boolean unread) throws Exception {
        both();
        if (unread) {
            a.getOutputStream().write(1);
        }
        Thread writer = new Thread(() -> System.out.println("  its write: " + said(() -> {
            b.getOutputStream().write(new byte[bytes]);
            return "ok";
        })));
        writer.start();
        rests();
        b.close();
        writer.join();
        rests();
        System.out.println(bytes + (unread ? " and one unread" : "") + ": " + all(a));
    }

    public static void main(String[] args) throws Exception {
        closes(5, false);
        closes(5, true);
        closes(100_000, true);
        closes(1_000_000, false);
        closes(1_000_000, true);

        both();
        b.getOutputStream().write(new byte[100]);
        b.setSoLinger(true, 0);
        rests();
        b.close();
        rests();
        System.out.println("linger 0: " + all(a));

        for (boolean unread : new boolean[] {false, true}) {
            both();
            a.getOutputStream().write(1);
            if (!unread) {
                b.getInputStream().read();
            }
            b.close();
            rests();
            String first = write(a);
            rests();
            System.out.println("closed" + (unread ? ", one unread" : "") + ": " + first + "; " + write(a) + "; " + write(a) + "; " + all(a));
        }

        try (ServerSocket s = new ServerSocket(0, 2, HERE)) {
            for (int i = 0; i < 3; i++) {
                System.out.println("backlog 2: " + said(() -> new Socket(HERE, s.getLocalPort()).isConnected()));
            }
            InetSocketAddress at = new InetSocketAddress(HERE, s.getLocalPort());
            System.out.println("with time: " + said(() -> {
                new Socket().connect(at, 1500);
                return "ok";
            }));
        }
        try (ServerSocket s = new ServerSocket(0, 5, HERE)) {
            Socket c = new Socket(HERE, s.getLocalPort());
            c.getOutputStream().write(new byte[10]);
            c.setSoLinger(true, 0);
            c.close();
            rests();
            System.out.println("reset before accept: " + all(s.accept()));
        }
        ServerSocket s = new ServerSocket(0, 5, HERE);
        a = new Socket(HERE, s.getLocalPort());
        b = s.accept();
        b.close();
        s.close();
        a.close();
        System.out.println("again at its port: " + said(() -> {
            new ServerSocket(s.getLocalPort(), 5, HERE).close();
            return "ok";
        }));

        try (ServerSocketChannel l = ServerSocketChannel.open().bind(new InetSocketAddress(HERE, 0));
                SocketChannel c = SocketChannel.open(l.getLocalAddress()); SocketChannel d = l.accept()) {
            c.configureBlocking(false);
            ByteBuffer big = ByteBuffer.allocateDirect(16 << 20);
            System.out.println("without waiting: " + c.write(big) + " " + c.write(big));
            ByteBuffer to = ByteBuffer.allocateDirect(65_536);
            while (to.hasRemaining()) {
                d.read(to);
            }
            rests();
            System.out.println("65,536 are read: " + (c.write(big) > 0));
        }

        try (DatagramSocket to = new DatagramSocket(0, HERE); DatagramSocket from = new DatagramSocket(0, HERE)) {
            System.out.println("datagrams, room " + to.getReceiveBufferSize());
            for (int i = 0; i < 70; i++) {
                from.send(new DatagramPacket(new byte[1000], 1000, HERE, to.getLocalPort()));
            }
            rests();
            to.setSoTimeout(200);
            int n = 0;
            try {
                for (; ; n++) {
                    to.receive(new DatagramPacket(new byte[1000], 1000));
                }
            } catch (SocketTimeoutException e) {
                System.out.println("kept " + n);
            }
            System.out.println("65508: " + said(() -> {
                from.send(new DatagramPacket(new byte[65_508], 65_508, HERE, to.getLocalPort()));
                return "ok";
            }));
        }
        DatagramSocket gone = new DatagramSocket(0, HERE);
        int port = gone.getLocalPort();
        gone.close();
        try (DatagramSocket from = new DatagramSocket(0, HERE)) {
            from.connect(HERE, port);
            for (int i = 0; i < 2; i++) {
                System.out.println("to nobody: " + said(() -> {
                    from.send(new DatagramPacket(new byte[1], 1));
                    return "ok";
                }));
                rests();
            }
            System.out.println("and then: " + said(() -> {
                from.setSoTimeout(100);
                from.receive(new DatagramPacket(new byte[1], 1));
                return "ok";
            }));
        }
        System.exit(0);
    }
}
