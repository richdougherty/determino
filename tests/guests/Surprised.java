import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;

/** What a system does now and then, and programs seldom think of. */
public class Surprised {
    static void processors() {
        System.out.println(Runtime.getRuntime().availableProcessors());
        between();
        System.out.println(Runtime.getRuntime().availableProcessors());
    }

    static void between() {}

    static void name() throws Exception {
        for (InetAddress a : InetAddress.getAllByName("db.example")) {
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress(a, 5432), 1000);
                System.out.println(a + " answers");
            } catch (SocketTimeoutException e) {
                System.out.println(a + " doesn't answer");
            }
        }
    }

    static void listens() throws Exception {
        try (ServerSocket s = new ServerSocket(5432)) {
            s.accept().close();
        }
    }

    static void sends(String to) throws Exception {
        try (DatagramChannel c = DatagramChannel.open()) {
            var there = new InetSocketAddress(to, 7000);
            c.send(ByteBuffer.wrap(new byte[200]), there);
            c.send(ByteBuffer.wrap(new byte[100]), there);
            between();
        }
    }

    static void receives() throws Exception {
        try (DatagramChannel c = DatagramChannel.open(); Selector s = Selector.open()) {
            c.bind(new InetSocketAddress(7000)).configureBlocking(false).register(s, SelectionKey.OP_READ);
            for (int i = 0; i < 2; i++) {
                int ready = s.select();
                s.selectedKeys().clear();
                ByteBuffer b = ByteBuffer.allocate(500);
                System.out.println(ready + " ready: " + (c.receive(b) == null ? "nothing" : b.position() + " bytes"));
            }
        }
    }

    public static void main(String[] args) throws Exception {
        switch (args[0]) {
            case "processors" -> processors();
            case "name" -> name();
            case "listens" -> listens();
            case "sends" -> sends(args[1]);
            case "receives" -> receives();
        }
    }
}
