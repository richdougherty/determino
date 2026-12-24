package examples.jdk;

import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * java.util.concurrent's collections as the program uses them (THREAD_SAFE copies: each call one step, waiting a step
 * of its own), and the program's lambdas they run under their locks.
 */
public final class ThreadSafeCollections {
    private ThreadSafeCollections() {}

    private static void both(Runnable a, Runnable b) throws InterruptedException {
        Thread ta = new Thread(a, "a");
        Thread tb = new Thread(b, "b");
        ta.start();
        tb.start();
        ta.join();
        tb.join();
    }

    static int plain;

    /** A read and a write of a plain field, between which another thread can run: the value, plus one. */
    private static Integer bump(Integer v) {
        int x = plain;
        plain = x + 1;
        return v == null ? 1 : v + 1;
    }

    /** Two threads compute the same key: ConcurrentHashMap runs each lambda holding the bin's lock. */
    public static String computeOneKey() throws InterruptedException {
        plain = 0;
        Map<String, Integer> m = new ConcurrentHashMap<>();
        both(() -> m.compute("k", (k, v) -> bump(v)), () -> m.compute("k", (k, v) -> bump(v)));
        return "plain=" + plain + " k=" + m.get("k");
    }

    /** Two threads compute keys in different bins ("a" and "b" in a table of 16): nothing orders the lambdas. */
    public static String computeTwoKeys() throws InterruptedException {
        plain = 0;
        Map<String, Integer> m = new ConcurrentHashMap<>();
        both(() -> m.compute("a", (k, v) -> bump(v)), () -> m.compute("b", (k, v) -> bump(v)));
        return "plain=" + plain + " a=" + m.get("a") + " b=" + m.get("b");
    }

    /** Hashtable runs the lambda holding the table's monitor, so even different keys never interleave. */
    public static String hashtableTwoKeys() throws InterruptedException {
        plain = 0;
        Map<String, Integer> m = new java.util.Hashtable<>();
        both(() -> m.compute("a", (k, v) -> bump(v)), () -> m.compute("b", (k, v) -> bump(v)));
        return "plain=" + plain;
    }

    /** A synchronized wrapper runs the lambda holding its mutex: different keys never interleave either. */
    public static String synchronizedMapTwoKeys() throws InterruptedException {
        plain = 0;
        Map<String, Integer> m = java.util.Collections.synchronizedMap(new java.util.HashMap<>());
        both(() -> m.compute("a", (k, v) -> bump(v)), () -> m.compute("b", (k, v) -> bump(v)));
        return "plain=" + plain;
    }

    /** The program's own ReentrantLock (a copy, as the blocking queues' are) around a read and a write. */
    public static String reentrantLock() throws InterruptedException {
        plain = 0;
        java.util.concurrent.locks.Lock lock = new java.util.concurrent.locks.ReentrantLock();
        Runnable increment = () -> {
            lock.lock();
            try {
                bump(null);
            } finally {
                lock.unlock();
            }
        };
        both(increment, increment);
        return "plain=" + plain;
    }

    /**
     * Each thread's lambda computes the key the other thread is computing: on a JVM each holds its own bin's lock and
     * waits for the other's, which can deadlock.
     */
    public static String crossedComputes() throws InterruptedException {
        Map<String, Integer> m = new ConcurrentHashMap<>();
        both(
                () -> m.computeIfAbsent("a", k -> m.computeIfAbsent("b", j -> 1) + 1),
                () -> m.computeIfAbsent("b", k -> m.computeIfAbsent("a", j -> 1) + 1));
        return "a=" + m.get("a") + " b=" + m.get("b");
    }

    /** One thread computes a key under a lock of the program's; the other's lambda takes that lock: can deadlock. */
    public static String lambdaTakesALock() throws InterruptedException {
        Map<String, Integer> m = new ConcurrentHashMap<>();
        Object lock = new Object();
        both(
                () -> {
                    synchronized (lock) {
                        m.compute("k", (k, v) -> v == null ? 1 : v + 1);
                    }
                },
                () -> m.compute("k", (k, v) -> {
                    synchronized (lock) {
                        return v == null ? 1 : v + 1;
                    }
                }));
        return "k=" + m.get("k");
    }

    /**
     * A lambda that computes, in the same map, a key in the same bin (1 and 17 in a table of 16): what the JDK's code
     * does with it, on one thread.
     */
    public static String reentersItsBin() {
        Map<Integer, Integer> m = new ConcurrentHashMap<>();
        try {
            m.computeIfAbsent(1, k -> m.computeIfAbsent(17, j -> 17) + 1);
            return "m=" + m;
        } catch (IllegalStateException e) {
            return e.getMessage();
        }
    }

    /** A check and then an act, as two calls: another thread's put can come between. */
    public static String checkThenAct() throws InterruptedException {
        Map<String, Integer> m = new ConcurrentHashMap<>();
        m.put("k", 0);
        Runnable increment = () -> m.put("k", m.get("k") + 1);
        both(increment, increment);
        return "k=" + m.get("k");
    }

    /** The same increment as one call, merge: never lost. */
    public static String merged() throws InterruptedException {
        Map<String, Integer> m = new ConcurrentHashMap<>();
        Runnable increment = () -> m.merge("k", 1, Integer::sum);
        both(increment, increment);
        return "k=" + m.get("k");
    }

    static int data;

    /** A take on an empty queue, which waits for the other thread's put, sees what it wrote before the put. */
    public static String takeWaits() throws InterruptedException {
        data = 0;
        BlockingQueue<String> q = new LinkedBlockingQueue<>();
        String[] got = new String[1];
        int[] seen = new int[1];
        both(
                () -> {
                    try {
                        got[0] = q.take();
                        seen[0] = data;
                    } catch (InterruptedException e) {
                        throw new RuntimeException(e);
                    }
                },
                () -> {
                    data = 42;
                    q.add("x");
                });
        return "got " + got[0] + " data=" + seen[0];
    }

    /** A producer puts 1..4 into a queue of one place (each put waits for a take), a consumer takes four. */
    public static String producerConsumer() throws InterruptedException {
        BlockingQueue<Integer> q = new LinkedBlockingQueue<>(1);
        int[] sum = new int[1];
        both(
                () -> {
                    try {
                        for (int i = 1; i <= 4; i++) {
                            q.put(i);
                        }
                    } catch (InterruptedException e) {
                        throw new RuntimeException(e);
                    }
                },
                () -> {
                    try {
                        for (int i = 0; i < 4; i++) {
                            sum[0] = sum[0] * 10 + q.take();
                        }
                    } catch (InterruptedException e) {
                        throw new RuntimeException(e);
                    }
                });
        return "taken " + sum[0];
    }

    /** What one thread wrote before a put is seen by the thread that gets the value. */
    public static String publishedThroughAMap() throws InterruptedException {
        data = 0;
        Map<String, Integer> m = new ConcurrentHashMap<>();
        int[] seen = {-1};
        both(
                () -> {
                    data = 42;
                    m.put("k", 1);
                },
                () -> {
                    if (m.get("k") != null) {
                        seen[0] = data;
                    }
                });
        return seen[0] == 0 ? "stale" : "ok";
    }

    static boolean ready;

    /**
     * One thread awaits a condition; the other signals it, lets the lock go, takes it again and waits forever holding
     * it, so the run ends in a deadlock, in some runs with the first thread reacquiring the lock in the copy's code.
     */
    public static String signalledWhileTheLockIsHeld() throws InterruptedException {
        ready = false;
        ReentrantLock lock = new ReentrantLock();
        Condition c = lock.newCondition();
        Object forever = new Object();
        both(
                () -> {
                    lock.lock();
                    try {
                        while (!ready) {
                            c.await();
                        }
                    } catch (InterruptedException e) {
                        throw new RuntimeException(e);
                    } finally {
                        lock.unlock();
                    }
                },
                () -> {
                    lock.lock();
                    ready = true;
                    c.signal();
                    lock.unlock();
                    lock.lock(); // Before the first thread has it back, in some runs.
                    synchronized (forever) {
                        try {
                            while (true) {
                                forever.wait(); // Woken only spuriously.
                            }
                        } catch (InterruptedException e) {
                            throw new RuntimeException(e);
                        }
                    }
                });
        return "never";
    }
}
