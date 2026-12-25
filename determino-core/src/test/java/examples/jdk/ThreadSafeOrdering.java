package examples.jdk;

import java.lang.invoke.VarHandle;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;

/**
 * Store buffering (Dekker's test) with a call into a THREAD_SAFE copy between each thread's write and read. On a real
 * JVM {@code ConcurrentHashMap.get} is an acquire load, which doesn't order an earlier plain store before a later
 * plain load: both threads can read 0, under the JMM, on ARM64 and on x86 (TSO's store buffer). In determino such a
 * lock-free read is an acquire only ({@code JdkSync.LOCK_FREE_READS}); other calls stay full fences.
 */
public final class ThreadSafeOrdering {
    private ThreadSafeOrdering() {}

    private static final class Cell {
        int x, y, r1, r2;
        volatile int v;
    }

    private static void both(Runnable a, Runnable b) throws InterruptedException {
        Thread ta = new Thread(a, "a");
        Thread tb = new Thread(b, "b");
        ta.start();
        tb.start();
        ta.join();
        tb.join();
    }

    /** The control: nothing between the write and the read. */
    public static String plain() throws InterruptedException {
        Cell c = new Cell();
        both(() -> {
            c.x = 1;
            c.r1 = c.y;
        }, () -> {
            c.y = 1;
            c.r2 = c.x;
        });
        return c.r1 + " " + c.r2;
    }

    /** A get on a map with both keys already in it (so each get reads its bin with an acquire) between them. */
    public static String mapGetBetween() throws InterruptedException {
        Cell c = new Cell();
        Map<String, Integer> m = new ConcurrentHashMap<>();
        m.put("a", 1);
        m.put("b", 2);
        both(() -> {
            c.x = 1;
            m.get("a");
            c.r1 = c.y;
        }, () -> {
            c.y = 1;
            m.get("b");
            c.r2 = c.x;
        });
        return c.r1 + " " + c.r2;
    }

    /**
     * A put into a map of its own between each thread's write and read. The JMM allows {@code 0 0} (a put is a release
     * and its CAS's volatile write, neither of which orders a later plain load), but on x86 the CAS is a locked
     * instruction, which drains the store buffer; determino keeps a put a full fence everywhere, so never {@code 0 0}.
     */
    public static String mapPutBetween() throws InterruptedException {
        Cell c = new Cell();
        Map<String, Integer> ma = new ConcurrentHashMap<>();
        Map<String, Integer> mb = new ConcurrentHashMap<>();
        both(() -> {
            c.x = 1;
            ma.put("a", 1);
            c.r1 = c.y;
        }, () -> {
            c.y = 1;
            mb.put("b", 1);
            c.r2 = c.x;
        });
        return c.r1 + " " + c.r2;
    }

    /**
     * Message passing through a map: a write, then a put; a get that finds the key then reads the write. The JDK
     * promises the put happens before the get that sees it, so a found key always reads 1 ({@code -1}: not found).
     */
    public static String putThenGetPublishes() throws InterruptedException {
        Cell c = new Cell();
        Map<String, Integer> m = new ConcurrentHashMap<>();
        both(() -> {
            c.x = 1;
            m.put("k", 1);
        }, () -> c.r2 = m.get("k") == null ? -1 : c.x);
        return String.valueOf(c.r2);
    }

    /**
     * A flag and a registry: one thread raises a volatile flag and then looks whether the other's entry is there; the
     * other puts its entry and then looks at the flag. One of them sees the other's ({@code false 0} on no JVM): the get
     * is a volatile load, which waits for the store of the flag.
     */
    public static String flagThenMapGet() throws InterruptedException {
        Map<String, Integer> m = new ConcurrentHashMap<>();
        return flagThenLook(() -> m.put("k", 1), () -> m.get("k") != null);
    }

    /** The same with a list that is copied when written. */
    public static String flagThenListSize() throws InterruptedException {
        List<String> l = new CopyOnWriteArrayList<>();
        return flagThenLook(() -> l.add("k"), () -> l.size() == 1);
    }

    private static String flagThenLook(Runnable change, BooleanSupplier look) throws InterruptedException {
        Cell c = new Cell();
        boolean[] saw = {false};
        both(
                () -> {
                    c.v = 1;
                    saw[0] = look.getAsBoolean();
                },
                () -> {
                    change.run();
                    c.r2 = c.v;
                });
        return saw[0] + " " + c.r2;
    }

    /** The flag is plain, with a full fence after it and one before it is read. */
    public static String fencedFlagThenMapGet() throws InterruptedException {
        Cell c = new Cell();
        Map<String, Integer> m = new ConcurrentHashMap<>();
        both(
                () -> {
                    c.x = 1;
                    VarHandle.fullFence();
                    c.r1 = m.get("k") == null ? 0 : 1;
                },
                () -> {
                    m.put("k", 1);
                    VarHandle.fullFence();
                    c.r2 = c.x;
                });
        return (c.r1 == 1) + " " + c.r2;
    }

    /** Store buffering with a call between each thread's write and read that ends in a native method of the JVM's. */
    public static String nativeCallBetween(String call) throws InterruptedException {
        Cell c = new Cell();
        Runnable between = nativeCall(call); // Chosen here: what a thread calls to choose sends its stores on.
        both(
                () -> {
                    c.x = 1;
                    between.run();
                    c.r1 = c.y;
                },
                () -> {
                    c.y = 1;
                    between.run();
                    c.r2 = c.x;
                });
        return c.r1 + " " + c.r2;
    }

    private static Runnable nativeCall(String call) {
        return switch (call) {
            case "none" -> () -> {};
            case "unpark" -> () -> LockSupport.unpark(Thread.currentThread());
            case "unpark, park" -> () -> {
                LockSupport.unpark(Thread.currentThread());
                LockSupport.park();
            };
            case "parkNanos" -> () -> LockSupport.parkNanos(1);
            case "yield" -> Thread::yield;
            case "sleep" -> () -> sleep(1);
            case "sleep(0)" -> () -> sleep(0);
            case "interrupt" -> () -> Thread.currentThread().interrupt();
            case "start" -> () -> new Thread(() -> {}).start();
            case "file" -> () -> new java.io.File("a").exists();
            default -> throw new IllegalArgumentException(call);
        };
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}
