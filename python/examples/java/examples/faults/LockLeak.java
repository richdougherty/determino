package examples.faults;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Workers append to a shared log under a {@code ReentrantLock}, carrying on after errors. Unlocking
 * outside a {@code finally} leaks the lock when anything in between throws: an
 * {@code OutOfMemoryError} from the allocation, and everyone else blocks forever.
 */
public final class LockLeak {
    public enum Bug {
        NONE,
        /** {@code lock(); ...; unlock();} with no {@code finally}. */
        NO_FINALLY
    }

    record Entry(String who, int n) {}

    public static String scenario(String bug) throws InterruptedException {
        Bug b = Bug.valueOf(bug);
        ReentrantLock lock = new ReentrantLock();
        List<Entry> log = new ArrayList<>();
        Runnable worker = () -> {
            for (int i = 0; i < 2; i++) {
                try {
                    if (b == Bug.NO_FINALLY) {
                        lock.lock();
                        log.add(new Entry(Thread.currentThread().getName(), i));
                        lock.unlock();
                    } else {
                        lock.lock();
                        try {
                            log.add(new Entry(Thread.currentThread().getName(), i));
                        } finally {
                            lock.unlock();
                        }
                    }
                } catch (OutOfMemoryError e) {
                    // Logged and carried on, like many servers do.
                }
            }
        };
        Thread t1 = new Thread(worker, "t1");
        Thread t2 = new Thread(worker, "t2");
        t1.start();
        t2.start();
        t1.join();
        t2.join();
        return "ok";
    }
}
