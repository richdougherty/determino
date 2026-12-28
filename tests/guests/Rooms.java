import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.channels.Pipe;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.ArrayList;
import java.util.List;

/** How much a kernel keeps for sockets that nobody reads, how many wait at a listener, and who gets a port. */
public class Rooms {
    static final InetAddress HERE = InetAddress.getLoopbackAddress();

    interface Act {
        Object go() throws Exception;
    }

    static void says(String what, Act a) {
        try {
            System.out.println(what + ": " + a.go());
        } catch (Exception e) {
            System.out.println(what + ": " + e);
        }
    }

    static int fill(SocketChannel c, int piece) throws Exception {
        c.configureBlocking(false);
        int all = 0;
        for (int n; (n = c.write(ByteBuffer.allocate(piece))) > 0;) all += n;
        return all;
    }

    static int datagrams(int size) throws Exception {
        try (DatagramChannel to = DatagramChannel.open().bind(new InetSocketAddress(HERE, 0));
                DatagramChannel from = DatagramChannel.open()) {
            for (int i = 0; i < 1000; i++) from.send(ByteBuffer.allocate(size), to.getLocalAddress());
            Thread.sleep(100);
            to.configureBlocking(false);
            int n = 0;
            while (to.receive(ByteBuffer.allocate(size)) != null) n++;
            return n;
        }
    }

    public static void main(String[] args) throws Exception {
        UnixDomainSocketAddress path = UnixDomainSocketAddress.of("/tmp/rooms");
        try (ServerSocketChannel s = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
            s.bind(path, 2);
            List<SocketChannel> all = new ArrayList<>();
            says("at a path wait", () -> {
                try {
                    while (all.size() < 9) {
                        SocketChannel c = SocketChannel.open(StandardProtocolFamily.UNIX);
                        c.configureBlocking(false);
                        if (!c.connect(path)) return all.size() + ", then not yet";
                        all.add(c);
                    }
                    return "all";
                } catch (Exception e) {
                    return all.size() + ", then " + e;
                }
            });
            SocketChannel other = s.accept(), one = all.get(0);
            says("a path's room", () -> fill(one, 3000));
            other.close();
            SocketChannel next = s.accept(), two = all.get(1);
            two.write(ByteBuffer.allocate(5));
            next.write(ByteBuffer.allocate(3));
            next.shutdownInput();
            says("written to who listens no more", () -> two.write(ByteBuffer.allocate(5)));
            next.close();
            two.configureBlocking(true);
            says("what is left", () -> two.read(ByteBuffer.allocate(9)));
            says("and then", () -> two.read(ByteBuffer.allocate(9)));
        }
        try (ServerSocket s = new ServerSocket(0, 2, HERE)) {
            List<Socket> all = new ArrayList<>();
            says("connected and not accepted", () -> {
                try {
                    while (all.size() < 9) {
                        Socket c = new Socket();
                        c.connect(s.getLocalSocketAddress(), 200);
                        all.add(c);
                    }
                    return "all";
                } catch (Exception e) {
                    return all.size() + ", then " + e;
                }
            });
        }
        try (ServerSocketChannel s = ServerSocketChannel.open().bind(new InetSocketAddress(HERE, 0));
                SocketChannel c = SocketChannel.open(s.getLocalAddress());
                SocketChannel o = s.accept()) {
            says("a connection's room", () -> {
                int all = 0;
                for (int n; (n = fill(c, 100_000)) > 0; Thread.sleep(100)) all += n;
                return all;
            });
        }
        says("datagrams of 1000", () -> datagrams(1000));
        says("datagrams of 9000", () -> datagrams(9000));
        try (ServerSocket any = new ServerSocket(0)) {
            says("one address beside any", () -> {
                try (ServerSocket s = new ServerSocket(any.getLocalPort(), 5, HERE);
                        Socket c = new Socket(HERE, any.getLocalPort())) {
                    s.setSoTimeout(100);
                    return s.accept().getPort() == c.getLocalPort();
                }
            });
            says("any beside any", () -> new ServerSocket(any.getLocalPort()));
        }
        says("another of its own addresses", () -> {
            try (ServerSocket s = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.2"))) {
                return "bound";
            }
        });
        try (DatagramSocket s = new DatagramSocket()) {
            says("a port from", () -> s.getLocalPort() >= 49152 ? "49152 on" : "below 49152");
        }
        Pipe p = Pipe.open();
        p.sink().configureBlocking(false);
        says("a pipe's room", () -> {
            int all = 0;
            for (int n; (n = p.sink().write(ByteBuffer.allocate(1000))) > 0;) all += n;
            return all;
        });
    }
}
