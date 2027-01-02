import java.io.IOException;
import java.lang.ref.Cleaner;
import java.lang.ref.WeakReference;
import java.lang.reflect.Proxy;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * Goes on for ever like GoesOn, through more of what a server does. Each argument names one part; without arguments
 * all parts take turns. No part keeps anything from one round to the next.
 */
public class GoesOnWide {
    static volatile int rounds;
    static int sum;
    static final Cleaner cleaner = Cleaner.create();
    static final ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1, r -> {
        Thread t = new Thread(r, "timer");
        t.setDaemon(true);
        return t;
    });

    static {
        // Without it a cancelled task stays in the queue until its time: the program itself would keep them all.
        timer.setRemoveOnCancelPolicy(true);
    }

    interface Part {
        void once(int i) throws Exception;
    }

    public static void main(String[] args) throws Exception {
        String[] names = args.length > 0 ? args : new String[] {"throws", "files", "channels", "datagrams", "virtual",
            "timers", "direct", "classes", "locks", "text", "prints"};
        Part[] parts = new Part[names.length];
        for (int p = 0; p < names.length; p++) {
            parts[p] = switch (names[p]) {
                case "throws" -> GoesOnWide::throwsOnce;
                case "files" -> GoesOnWide::files;
                case "channels" -> GoesOnWide::channels;
                case "datagrams" -> GoesOnWide::datagrams;
                case "virtual" -> GoesOnWide::virtual;
                case "timers" -> GoesOnWide::timers;
                case "direct" -> GoesOnWide::direct;
                case "classes" -> GoesOnWide::classes;
                case "locks" -> GoesOnWide::locks;
                case "text" -> GoesOnWide::text;
                case "prints" -> GoesOnWide::prints;
                default -> throw new IllegalArgumentException(names[p]);
            };
        }
        for (int i = 0; ; i++) {
            for (Part part : parts) {
                part.once(i);
            }
            rounds = i;
        }
    }

    /** An exception with another message each time, caught; and one that a stack walk reads. */
    static void throwsOnce(int i) {
        try {
            int[] few = new int[i % 3];
            sum += few[3 + i % 7];
        } catch (ArrayIndexOutOfBoundsException e) {
            sum += e.getMessage().length() + e.getStackTrace().length;
        }
        try {
            Integer.parseInt("no number " + i);
        } catch (NumberFormatException e) {
            sum += e.getMessage().length();
        }
        sum += StackWalker.getInstance().walk(frames -> (int) frames.count());
    }

    /** A file with another name each time: written, read through a channel, moved and deleted, in a directory of its own. */
    static void files(int i) throws IOException {
        Path dir = Files.createDirectories(Path.of("/tmp/wide-" + i % 5));
        Path file = dir.resolve("f" + i + ".txt");
        Files.writeString(file, "round " + i);
        try (FileChannel c = FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            ByteBuffer b = ByteBuffer.allocate(16);
            sum += c.read(b);
            c.force(true);
        }
        Path moved = Files.move(file, dir.resolve("g" + i + ".txt"));
        try (var all = Files.list(dir)) {
            sum += (int) all.count();
        }
        Files.delete(moved);
        if (i % 50 == 0) {
            Files.delete(dir);
        }
    }

    /** A connection through a selector: accepted, a few bytes each way, closed on both sides. */
    static void channels(int i) throws IOException {
        try (Selector selector = Selector.open(); ServerSocketChannel server = ServerSocketChannel.open()) {
            server.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
            server.configureBlocking(false);
            server.register(selector, SelectionKey.OP_ACCEPT);
            try (SocketChannel client = SocketChannel.open(server.getLocalAddress())) {
                selector.select();
                selector.selectedKeys().clear();
                try (SocketChannel accepted = server.accept()) {
                    client.write(ByteBuffer.wrap(("hello " + i).getBytes(StandardCharsets.UTF_8)));
                    ByteBuffer b = ByteBuffer.allocate(32);
                    accepted.configureBlocking(true);
                    sum += accepted.read(b);
                    accepted.write(ByteBuffer.wrap(new byte[] {1, 2, 3}));
                    b.clear();
                    sum += client.read(b);
                }
            }
        }
    }

    /** A datagram from one new socket to another. */
    static void datagrams(int i) throws IOException {
        try (DatagramSocket to = new DatagramSocket(0, InetAddress.getLoopbackAddress());
             DatagramSocket from = new DatagramSocket()) {
            byte[] said = ("datagram " + i).getBytes(StandardCharsets.UTF_8);
            from.send(new DatagramPacket(said, said.length, to.getLocalSocketAddress()));
            DatagramPacket got = new DatagramPacket(new byte[64], 64);
            to.receive(got);
            sum += got.getLength();
        }
    }

    /** Virtual threads that park and end, and a future that another thread completes. */
    static void virtual(int i) throws Exception {
        Thread[] all = new Thread[3];
        for (int t = 0; t < all.length; t++) {
            all[t] = Thread.ofVirtual().name("v" + i + "-" + t).start(() -> {
                Thread.yield();
                synchronized (GoesOnWide.class) {
                    sum++;
                }
            });
        }
        for (Thread t : all) {
            t.join();
        }
        Supplier<Integer> gives = () -> i;
        sum += CompletableFuture.supplyAsync(gives).thenApply(n -> n + 1).get();
    }

    /** A task that a timer runs later, and one that is cancelled before its time. */
    static void timers(int i) throws Exception {
        var later = timer.schedule(() -> i, 2, TimeUnit.MILLISECONDS);
        var never = timer.schedule(() -> i, 1, TimeUnit.HOURS);
        never.cancel(false);
        sum += later.get();
        Thread.sleep(0, 1000);
    }

    /** Memory outside the heap that a cleaner frees, and a weak reference that is cleared. */
    static void direct(int i) {
        ByteBuffer b = ByteBuffer.allocateDirect(256 + i % 64);
        b.putInt(0, i);
        sum += b.getInt(0);
        Object gone = new Object();
        cleaner.register(gone, () -> sum++);
        sum += new WeakReference<>(new int[8]).get() == null ? 0 : 1;
        if (i % 2000 == 0) {
            System.gc();
        }
    }

    /** A proxy class and a lambda's class for a loader of their own, which nothing keeps. */
    static void classes(int i) throws Exception {
        if (i % 20 != 0) {
            return;
        }
        ClassLoader loader = new ClassLoader(GoesOnWide.class.getClassLoader()) {};
        Runnable r = (Runnable) Proxy.newProxyInstance(loader, new Class<?>[] {Runnable.class}, (proxy, method, a) -> null);
        r.run();
        sum += r.getClass().getName().length();
        sum += Class.forName("java.util.concurrent.atomic.LongAdder").getMethods().length;
    }

    /** A lock and a monitor that two threads want, and a thread that is interrupted while it waits. */
    static void locks(int i) throws Exception {
        ReentrantLock lock = new ReentrantLock();
        Object monitor = new Object();
        lock.lock();
        Thread other = new Thread(() -> {
            lock.lock();
            lock.unlock();
            synchronized (monitor) {
                try {
                    monitor.wait();
                } catch (InterruptedException e) {
                    sum++;
                }
            }
        }, "other-" + i);
        other.start();
        while (!lock.hasQueuedThreads()) {
            Thread.onSpinWait();
        }
        lock.unlock();
        while (other.getState() != Thread.State.WAITING) {
            Thread.onSpinWait();
        }
        other.interrupt();
        other.join();
    }

    /** Texts that are interned, formatted and turned into bytes and back. */
    static void text(int i) {
        String s = ("interned " + i).intern();
        sum += String.format("%05d %s %.2f", i, s, i / 3.0).length();
        sum += new String(s.getBytes(StandardCharsets.UTF_16), StandardCharsets.UTF_16).hashCode();
        sum += Long.toHexString(System.nanoTime()).length() + (int) (System.currentTimeMillis() % 3);
    }

    /** A line on the console now and then, and one on the error stream. */
    static void prints(int i) {
        if (i % 1000 == 0) {
            System.out.println("round " + i);
            System.err.println("still going");
        }
    }
}
