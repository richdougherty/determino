import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import static java.nio.file.StandardOpenOption.*;

/** Threads, a socket and a file, all used as they should be: it prints the same however odd its run is. */
public class Sound {
    static final ArrayDeque<Integer> queue = new ArrayDeque<>();

    static int takes() throws InterruptedException {
        synchronized (queue) {
            while (queue.isEmpty()) queue.wait(50);
            return queue.remove();
        }
    }

    static void puts(int n) {
        synchronized (queue) {
            queue.add(n);
            queue.notifyAll();
        }
    }

    static byte[] text(int n) {
        byte[] all = new byte[n];
        for (int i = 0; i < n; i++) all[i] = (byte) (i * 31);
        return all;
    }

    static int sum(byte[] all) {
        int sum = 0;
        for (byte b : all) sum = sum * 17 + b;
        return sum;
    }

    static void byQueue() throws Exception {
        Thread puts = new Thread(() -> { for (int i = 1; i <= 100; i++) puts(i); });
        puts.start();
        int sum = 0;
        for (int i = 0; i < 100; i++) sum = sum * 3 + takes();
        puts.join();
        System.out.println("queue " + sum);
    }

    static void bySocket() throws Exception {
        try (ServerSocket s = new ServerSocket(0)) {
            Thread echo = new Thread(() -> {
                try (Socket c = s.accept()) {
                    var in = new DataInputStream(c.getInputStream());
                    var out = new DataOutputStream(c.getOutputStream());
                    byte[] all = new byte[in.readInt()];
                    in.readFully(all);
                    out.writeInt(sum(all));
                } catch (Exception e) {
                    System.out.println(e);
                }
            });
            echo.start();
            try (Socket c = new Socket(InetAddress.getLoopbackAddress(), s.getLocalPort())) {
                var out = new DataOutputStream(c.getOutputStream());
                out.writeInt(5000);
                out.write(text(5000));
                System.out.println("socket " + (new DataInputStream(c.getInputStream()).readInt() == sum(text(5000))));
            }
            echo.join();
        }
    }

    static void byFile() throws Exception {
        Path file = Path.of("sound");
        try (FileChannel c = FileChannel.open(file, CREATE, WRITE)) {
            ByteBuffer all = ByteBuffer.wrap(text(5000));
            while (all.hasRemaining()) c.write(all);
        }
        System.out.println("file " + (sum(Files.readAllBytes(file)) == sum(text(5000))));
        Files.delete(file);
    }

    static void byPool() throws Exception {
        var pool = Executors.newFixedThreadPool(3);
        var counts = new ConcurrentHashMap<Integer, Integer>();
        var lock = new ReentrantLock();
        var meets = new CyclicBarrier(3);
        int[] all = new int[1];
        List<Future<?>> done = new ArrayList<>();
        for (int t = 0; t < 3; t++) {
            done.add(pool.submit(() -> {
                meets.await();
                for (int i = 0; i < 30; i++) {
                    counts.merge(i % 7, 1, Integer::sum);
                    lock.lock();
                    try { all[0]++; } finally { lock.unlock(); }
                }
                return null;
            }));
        }
        for (Future<?> f : done) f.get();
        pool.shutdown();
        System.out.println("pool " + counts + " " + all[0] + " " + pool.awaitTermination(1, TimeUnit.MINUTES));
    }

    public static void main(String[] args) throws Exception {
        byQueue();
        bySocket();
        byFile();
        byPool();
    }
}
