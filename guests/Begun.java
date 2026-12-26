import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.AsynchronousFileChannel;
import java.nio.channels.AsynchronousServerSocketChannel;
import java.nio.channels.AsynchronousSocketChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;

/** Channels that begin something and tell later what came of it. */
public class Begun {
    static final InetAddress HERE = InetAddress.getLoopbackAddress();

    static String of(Future<?> f) throws InterruptedException {
        try {
            return String.valueOf(f.get());
        } catch (ExecutionException e) {
            return e.getCause().toString();
        }
    }

    static ByteBuffer bytes(String s) {
        return ByteBuffer.wrap(s.getBytes());
    }

    static void files() throws Exception {
        Path at = Path.of("/tmp/begun-guest");
        try (AsynchronousFileChannel c = AsynchronousFileChannel.open(at, StandardOpenOption.CREATE,
                StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            Future<Integer> one = c.write(bytes("begun"), 0), two = c.write(bytes(" and done"), 5);
            System.out.println("wrote " + of(one) + " " + of(two));
            ByteBuffer b = ByteBuffer.allocateDirect(8);
            System.out.println("read " + of(c.read(b, 6)) + " " + (char) b.get(0) + ", behind it " + of(c.read(b.clear(), 14)));
            FileLock lock = c.lock().get();
            System.out.println("locked " + lock.isValid());
            lock.release();
            System.out.println("size " + c.size());
        }
        System.out.println(Files.readString(at));
        Files.delete(at);
    }

    static void sockets() throws Exception {
        SocketAddress nobody;
        try (AsynchronousServerSocketChannel server = AsynchronousServerSocketChannel.open()) {
            server.bind(new InetSocketAddress(HERE, 0));
            nobody = server.getLocalAddress();
            Future<AsynchronousSocketChannel> comes = server.accept();
            AsynchronousSocketChannel a = AsynchronousSocketChannel.open();
            System.out.println("connected " + of(a.connect(nobody)));
            AsynchronousSocketChannel b = comes.get();
            System.out.println("each other's " + a.getLocalAddress().equals(b.getRemoteAddress()));
            // Begun before there is anything.
            ByteBuffer to = ByteBuffer.allocate(20);
            Future<Integer> read = b.read(to);
            System.out.println("yet " + read.isDone() + ", wrote " + of(a.write(bytes("hello"))) + ", read " + of(read) + " "
                    + new String(to.array(), 0, to.position()));
            // More than anybody keeps. Windows is done when it has taken all; others when they have taken some of it.
            Future<Integer> all = a.write(ByteBuffer.allocateDirect(10_000_000));
            Thread.sleep(100);
            boolean isDone = all.isDone();
            int most = isDone ? all.get() : 10_000_000;
            ByteBuffer big = ByteBuffer.allocateDirect(1 << 20);
            for (int n = 0; n < most; big.clear()) {
                n += b.read(big).get();
            }
            System.out.println("yet " + isDone + ", all of it " + (all.get() == 10_000_000));
            Future<Integer> none = b.read(to.clear());
            b.close();
            System.out.println("closed: " + of(none));
            System.out.println("the end " + of(a.read(to.clear())));
            a.close();
            Future<AsynchronousSocketChannel> never = server.accept();
            server.close();
            System.out.println("closed: " + of(never));
        }
        try (AsynchronousSocketChannel c = AsynchronousSocketChannel.open()) {
            System.out.println("nobody: " + of(c.connect(nobody)));
        }
    }

    public static void main(String[] args) throws Exception {
        files();
        sockets();
    }
}
