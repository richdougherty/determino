package examples.jdk;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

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
}
