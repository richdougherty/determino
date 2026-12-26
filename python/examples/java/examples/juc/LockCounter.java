package examples.juc;

import java.util.concurrent.locks.ReentrantLock;

/** Two threads increment a plain counter under a real java.util.concurrent ReentrantLock. */
public final class LockCounter {
    public enum Bug {
        NONE,
        /** One thread forgets to lock. */
        ONE_UNLOCKED
    }

    private static int count;

    public static String scenario(String bug) throws InterruptedException {
        Bug b = Bug.valueOf(bug);
        ReentrantLock lock = new ReentrantLock();
        Thread t1 = new Thread(() -> add(lock, true), "t1");
        Thread t2 = new Thread(() -> add(lock, b != Bug.ONE_UNLOCKED), "t2");
        t1.start();
        t2.start();
        t1.join();
        t2.join();
        return "count=" + count;
    }

    private static void add(ReentrantLock lock, boolean locked) {
        for (int i = 0; i < 5; i++) {
            if (locked) {
                lock.lock();
            }
            try {
                count++;
            } finally {
                if (locked) {
                    lock.unlock();
                }
            }
        }
    }
}
