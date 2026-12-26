import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;

/** Small programs about two ends of a connection, each with outcomes that few runs show. */
public class Connections {
    static ServerSocketChannel server;
    static SocketChannel a, b;
    static String one = "", two = "";

    /** What a read of so many bytes gives. */
    static String read(SocketChannel c) {
        try {
            int n = c.read(ByteBuffer.allocate(9));
            return n < 0 ? "the end" : "" + n;
        } catch (IOException e) {
            return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        }
    }

    static String write(SocketChannel c, int n) {
        try {
            return "" + c.write(ByteBuffer.allocate(n));
        } catch (IOException e) {
            return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        }
    }

    static void connect() throws IOException {
        a = SocketChannel.open(server.getLocalAddress());
        b = server.accept();
    }

    /** Runs both beside each other and says what they found. */
    static void both(Runnable x, Runnable y) throws InterruptedException {
        Thread s = new Thread(x), t = new Thread(y);
        s.start();
        t.start();
        s.join();
        t.join();
        System.out.println(one + " | " + two);
    }

    public static void main(String[] args) throws Exception {
        server = ServerSocketChannel.open().bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
        if (!args[0].equals("queued")) {
            connect();
        }
        switch (args[0]) {
            // One end writes two bytes and resets, the other reads twice and writes beside that.
            case "cut" -> {
                b.write(ByteBuffer.allocate(2));
                b.setOption(StandardSocketOptions.SO_LINGER, 0);
                b.close();
                both(() -> one = read(a) + ", " + read(a), () -> two = write(a, 1));
            }
            // One end writes and then reads to the end, the other writes three bytes and closes, reading nothing.
            case "unread" -> both(() -> one = write(a, 1) + ", " + read(a) + ", " + read(a), () -> {
                two = write(b, 3);
                close(b);
            });
            // Bytes on two connections, one after the other.
            case "overtaken" -> {
                SocketChannel a1 = a, b1 = b;
                connect();
                a.configureBlocking(false);
                a1.configureBlocking(false);
                both(() -> two = write(b1, 1) + ", " + write(b, 1), () -> {
                    String n = read(a);
                    one = n + ", " + read(a1);
                });
            }
            // The other end is closed already.
            case "late" -> {
                b.close();
                both(() -> one = write(a, 1), () -> { });
                both(() -> one = write(a, 1), () -> { });
            }
            // Connected and written, and nobody had accepted it when the listener closed.
            case "queued" -> {
                a = SocketChannel.open(server.getLocalAddress());
                both(() -> one = write(a, 1) + ", " + read(a), () -> close(server));
            }
            // Closed while another thread reads from it.
            case "asleep" -> both(() -> one = read(b), () -> {
                close(b);
                two = write(a, 1) + ", " + read(a);
            });
            // A write of more than there is room for.
            case "long" -> {
                b.setOption(StandardSocketOptions.SO_LINGER, 0);
                both(() -> one = write(a, 8_000_000), () -> close(b));
            }
        }
    }

    static void close(java.io.Closeable c) {
        try {
            c.close();
        } catch (IOException e) {
            System.out.println(e);
        }
    }
}
