import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;

/** Goes on for ever, and needs no more room from one round to the next: of the heap, files, threads, sockets or time. */
public class GoesOn {
    static int plain;
    static volatile int rounds;
    static final ConcurrentHashMap<Integer, String> last = new ConcurrentHashMap<>();

    public static void main(String[] args) throws Exception {
        BlockingQueue<int[]> queue = new ArrayBlockingQueue<>(16);
        Thread taker = new Thread(() -> takes(queue));
        taker.setDaemon(true);
        taker.start();
        for (int i = 0; ; i++) {
            queue.put(new int[] {i, i ^ 0x55});
            last.put(i % 100, "round " + i);
            for (int k = 0; k < 200; k++) {
                plain += k;
            }
            if (i % 500 == 0) {
                files(i);
            }
            if (i % 2_000 == 0) {
                sockets(i);
                Thread.sleep(1);
            }
            if (i % 100 == 0) {
                Thread other = new Thread(() -> plain++);
                other.start();
                other.join();
            }
            rounds = i;
        }
    }

    static void takes(BlockingQueue<int[]> queue) {
        try {
            while (true) {
                int[] of = queue.take();
                if ((of[0] ^ 0x55) != of[1]) {
                    throw new AssertionError(of[0]);
                }
            }
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    static void files(int i) throws Exception {
        Path one = Path.of("one");
        Files.writeString(one, "round " + i);
        if (!Files.readString(one).endsWith(" " + i)) {
            throw new AssertionError(i);
        }
        Files.move(one, Path.of("two"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    static void sockets(int i) throws Exception {
        try (ServerSocket server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
                Socket a = new Socket(server.getInetAddress(), server.getLocalPort());
                Socket b = server.accept()) {
            OutputStream out = a.getOutputStream();
            out.write(i);
            InputStream in = b.getInputStream();
            if (in.read() != (i & 255)) {
                throw new AssertionError(i);
            }
        }
    }
}
