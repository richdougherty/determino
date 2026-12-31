import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.PortUnreachableException;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;

/// Asks for datagrams again and again without ever waiting: by `receive`, by `selectNow`, or for the word that nobody has the
/// port. With `waits` it waits, and with `far` it asks for what another machine sends.
public class AsksInVain {
    static DatagramChannel at(int port) throws Exception {
        var c = DatagramChannel.open().bind(new InetSocketAddress(port));
        c.configureBlocking(false);
        return c;
    }

    static void send(int port, int... all) throws Exception {
        try (var out = DatagramChannel.open()) {
            var to = new InetSocketAddress(InetAddress.getLoopbackAddress(), port);
            for (int b : all) out.send(ByteBuffer.wrap(new byte[] {(byte) b}), to);
        }
    }

    static int next(DatagramChannel in) throws Exception {
        var room = ByteBuffer.allocate(8);
        while (in.receive(room) == null) { }
        return room.get(0);
    }

    public static void main(String[] args) throws Exception {
        switch (args[0]) {
            case "receive" -> {
                var in = at(5000);
                send(5000, 1, 2, 3);
                System.out.println(next(in) + " " + next(in) + " " + next(in));
            }
            case "select" -> {
                var selector = Selector.open();
                for (int port : new int[] {5000, 5001}) at(port).register(selector, SelectionKey.OP_READ, port);
                send(5001, 1);
                send(5000, 2);
                var came = new java.util.TreeMap<Object, Integer>();
                while (came.size() < 2) {
                    if (selector.selectNow() == 0) continue;
                    for (var key : selector.selectedKeys()) {
                        came.put(key.attachment(), next((DatagramChannel) key.channel()));
                    }
                    selector.selectedKeys().clear();
                }
                System.out.println(came);
            }
            case "nobody" -> {
                var in = at(5000).connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), 5009));
                in.write(ByteBuffer.wrap(new byte[1]));
                try {
                    while (in.read(ByteBuffer.allocate(8)) == 0) { }
                } catch (PortUnreachableException e) {
                    System.out.println("nobody is there");
                }
            }
            case "waits" -> {
                var in = at(5000);
                in.configureBlocking(true);
                send(5000, 1);
                System.out.println(next(in));
            }
            case "answers" -> {
                var in = DatagramChannel.open().bind(new InetSocketAddress(5000));
                var room = ByteBuffer.allocate(8);
                var from = in.receive(room);
                in.send(room.flip(), from);
            }
            case "far-asks" -> {
                var in = at(5001);
                in.send(ByteBuffer.wrap(new byte[] {5}), new InetSocketAddress("m0", 5000));
                System.out.println(next(in));
            }
            case "far" -> System.out.println(next(at(5000)));
            case "sends" -> {
                try (var out = DatagramChannel.open()) {
                    out.send(ByteBuffer.wrap(new byte[] {7}), new InetSocketAddress("m0", 5000));
                }
            }
        }
    }
}
