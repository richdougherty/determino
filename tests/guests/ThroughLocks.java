import java.util.ArrayDeque;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.locks.ReentrantLock;

/** Two threads that come one after the other here, and what puts them in order: only by chance, or on purpose. */
public class ThroughLocks {
    static final Object LOCK = new Object();
    static final ReentrantLock REENTRANT = new ReentrantLock();
    static int byChance, byChanceOfReentrant, halfGuarded;
    static int counts, others;
    static int leftByFlag, leftInQueue, leftByReentrant, leftByWait, started, ended, latched, leftInJdkQueue, guarded;
    static boolean ready, readyToo, noted;
    static final ArrayDeque<String> QUEUE = new ArrayDeque<>();
    static final LinkedBlockingQueue<String> BLOCKING = new LinkedBlockingQueue<>();
    static final CountDownLatch LATCH = new CountDownLatch(1);

    static void first() throws Exception {
        byChance = 1;
        halfGuarded = 1;
        synchronized (LOCK) { counts++; guarded++; }
        byChanceOfReentrant = 1;
        REENTRANT.lock();
        try { counts += 2; } finally { REENTRANT.unlock(); }

        leftByFlag = 1;
        synchronized (ThroughLocks.class) { ready = true; }
        leftInQueue = 1;
        synchronized (QUEUE) { QUEUE.add("work"); }
        leftByReentrant = 1;
        REENTRANT.lock();
        try { noted = true; } finally { REENTRANT.unlock(); }
        leftInJdkQueue = 1;
        BLOCKING.put("work");
        latched = 1;
        LATCH.countDown();
        leftByWait = 1;
        synchronized (BLOCKING) { readyToo = true; BLOCKING.notifyAll(); }
        ended = 1;
    }

    static void second() throws Exception {
        int seen = started;
        synchronized (LOCK) { others++; guarded(); seen += halfGuarded; }
        seen += byChance;
        REENTRANT.lock();
        try { others += 2; } finally { REENTRANT.unlock(); }
        seen += byChanceOfReentrant;

        boolean is;
        synchronized (ThroughLocks.class) { is = ready; }
        if (is) seen += leftByFlag;
        String work;
        synchronized (QUEUE) { work = QUEUE.poll(); }
        if (work != null) seen += leftInQueue;
        REENTRANT.lock();
        try { is = noted; } finally { REENTRANT.unlock(); }
        if (is) seen += leftByReentrant;
        if (BLOCKING.take() != null) seen += leftInJdkQueue;
        LATCH.await();
        seen += latched;
        synchronized (BLOCKING) { while (!readyToo) BLOCKING.wait(); }
        seen += leftByWait;
        System.out.println(seen);
    }

    /** In a section of its own: a value that both use under the lock would put them in order. */
    static void guarded() { }

    public static void main(String[] a) throws Exception {
        started = 1;
        Thread first = new Thread(() -> { try { first(); } catch (Exception e) { throw new RuntimeException(e); } }, "first");
        Thread second = new Thread(() -> { try { second(); } catch (Exception e) { throw new RuntimeException(e); } }, "second");
        first.start();
        second.start();
        first.join();
        second.join();
        System.out.println(ended);
    }
}
