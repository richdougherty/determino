package examples.juc;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/** Two threads each need two ReentrantLocks, taken in opposite orders. */
public final class LockOrdering {
    public enum Bug {
        NONE,
        /** lock() both, in opposite orders: the classic deadlock. */
        BLOCKING_LOCKS
    }

    public static String scenario(String bug) throws InterruptedException {
        Bug b = Bug.valueOf(bug);
        ReentrantLock x = new ReentrantLock();
        ReentrantLock y = new ReentrantLock();
        Thread t1 = new Thread(() -> both(b, x, y), "t1");
        Thread t2 = new Thread(() -> both(b, y, x), "t2");
        t1.start();
        t2.start();
        t1.join();
        t2.join();
        return "ok";
    }

    private static void both(Bug bug, ReentrantLock first, ReentrantLock second) {
        if (bug == Bug.BLOCKING_LOCKS) {
            first.lock();
            try {
                second.lock();
                second.unlock();
            } finally {
                first.unlock();
            }
            return;
        }
        // Take the first, then try for the second; back off and retry if it's busy.
        while (true) {
            first.lock();
            try {
                if (second.tryLock(1, TimeUnit.MILLISECONDS)) {
                    second.unlock();
                    return;
                }
            } catch (InterruptedException e) {
                return;
            } finally {
                first.unlock();
            }
            Thread.yield();
        }
    }
}
