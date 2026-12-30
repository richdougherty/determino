import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.locks.ReentrantLock;

/** One thing after another that two threads use, some of them without an order. */
public class Races {
    static int plain, locked, guarded, beforeReady, beforeStart, beforeEnd, counted;
    static volatile boolean ready;
    static volatile int seen;
    static final Object lock = new Object();
    static final ReentrantLock guard = new ReentrantLock();
    static final CountDownLatch latch = new CountDownLatch(1);
    static final List<String> list = new ArrayList<>();
    static final ConcurrentHashMap<String, Integer> map = new ConcurrentHashMap<>();
    static final byte[] bytes = new byte[8];

    static void both(int n) {
        synchronized (lock) {
            locked++;
        }
        guard.lock();
        try {
            guarded++;
        } finally {
            guard.unlock();
        }
        map.merge("a", 1, Integer::sum);
        seen = n;
        bytes[n] = 1; // Each its own.
    }

    public static void main(String[] args) throws Exception {
        beforeStart = 1;
        Thread other = new Thread(() -> {
            both(beforeStart);
            plain = 1; // A race.
            list.add("other"); // A race.
            while (!ready) {
                Thread.onSpinWait();
            }
            counted = beforeReady;
            latch.countDown();
            beforeEnd = 1;
        }, "other");
        other.start();
        both(2);
        int before = plain;
        list.add("main");
        beforeReady = 1;
        ready = true;
        latch.await();
        before += counted;
        other.join();
        System.out.println(before + beforeEnd + "/" + locked + "/" + guarded);
    }
}
