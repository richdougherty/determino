package probe.left;

import java.util.concurrent.locks.LockSupport;

/**
 * A wait that an interrupt ends clears the thread's interrupt status, and another thread that asks meanwhile
 * whether it is interrupted sees it before the clearing or after. Told: x when it asked, what it saw, x after.
 * "1 interrupted 1" is the one that was lost: the waiter has set x and is not yet cleared.
 */
public class InterruptClears {
    static volatile int x;
    static volatile boolean go;

    interface Waits {
        void now() throws InterruptedException;
    }

    private static Object asked(boolean itself, Thread other, Waits wait) throws Exception {
        x = 0;
        go = false;
        Thread a = new Thread(() -> {
            if (itself) {
                Thread.currentThread().interrupt();
                x = 1;
            }
            try {
                wait.now();
            } catch (InterruptedException e) {
                x = 2;
            }
        });
        a.start();
        if (!itself) {
            a.interrupt();
        }
        int at = x;
        boolean seen = a.isInterrupted();
        int after = x;
        a.join();
        if (other != null) {
            go = true;
            LockSupport.unpark(other);
            other.join();
        }
        return at + (seen ? " interrupted " : " not ") + after;
    }

    public static Object sleeps() throws Exception {
        return asked(true, null, () -> Thread.sleep(1));
    }

    public static Object waits() throws Exception {
        Object lock = new Object();
        return asked(true, null, () -> {
            synchronized (lock) {
                lock.wait();
            }
        });
    }

    public static Object joins() throws Exception {
        Thread other = new Thread(() -> {
            while (!go) {
                LockSupport.park();
            }
        });
        other.start();
        return asked(true, other, other::join);
    }

    /** Interrupted by the asker, before the wait or in it. */
    public static Object woken() throws Exception {
        Object lock = new Object();
        return asked(false, null, () -> {
            synchronized (lock) {
                x = 1;
                lock.wait();
            }
        });
    }
}
