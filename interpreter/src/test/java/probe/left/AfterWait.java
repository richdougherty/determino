package probe.left;

import java.util.concurrent.locks.LockSupport;

/** What a thread does first after it was woken, against what the waking thread does next: either may come first. */
public class AfterWait {
    static volatile int v;
    static volatile boolean go;

    interface Body {
        void run() throws Exception;
    }

    private static Object two(int[] seen, Body waits, Body wakes) throws Exception {
        Thread a = new Thread(() -> {
            try {
                waits.run();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        Thread b = new Thread(() -> {
            try {
                wakes.run();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        a.start();
        b.start();
        a.join();
        b.join();
        return "" + seen[0];
    }

    /** 2: it did not wait. */
    public static Object waits() throws Exception {
        Object lock = new Object();
        int[] seen = {2};
        return two(seen, () -> {
            synchronized (lock) {
                if (!go) {
                    lock.wait();
                    seen[0] = v;
                }
            }
        }, () -> {
            synchronized (lock) {
                go = true;
                lock.notify();
            }
            v = 1;
        });
    }

    public static Object parks() throws Exception {
        int[] seen = {2};
        Thread[] parked = new Thread[1];
        return two(seen, () -> {
            parked[0] = Thread.currentThread();
            go = true;
            LockSupport.park();
            seen[0] = v;
        }, () -> {
            if (go) {
                LockSupport.unpark(parked[0]);
                v = 1;
            } // else the first waits for ever
        });
    }

    /** With timeouts in the world: the sleep may be over before the other thread writes, or after. */
    public static Object sleeps() throws Exception {
        int[] seen = {2};
        return two(seen, () -> {
            Thread.sleep(10);
            seen[0] = v;
        }, () -> v = 1);
    }
}
