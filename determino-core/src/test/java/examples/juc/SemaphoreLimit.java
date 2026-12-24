package examples.juc;

import java.util.concurrent.Semaphore;

/** A Semaphore limits a section to one thread at a time. */
public final class SemaphoreLimit {
    public enum Bug {
        NONE,
        /** Releases in finally even when tryAcquire failed: the semaphore gains permits. */
        RELEASE_WITHOUT_ACQUIRE
    }

    private static int inside;
    private static int maxInside;

    public static String scenario(String bug) throws InterruptedException {
        Bug b = Bug.valueOf(bug);
        Semaphore permits = new Semaphore(1);
        Runnable worker = () -> {
            for (int i = 0; i < 2; i++) {
                boolean got = permits.tryAcquire();
                try {
                    if (got) {
                        inside++;
                        maxInside = Math.max(maxInside, inside);
                        Thread.yield();
                        inside--;
                    }
                } finally {
                    if (got || b == Bug.RELEASE_WITHOUT_ACQUIRE) {
                        permits.release();
                    }
                }
            }
        };
        Thread[] threads = {new Thread(worker, "t1"), new Thread(worker, "t2"), new Thread(worker, "t3")};
        for (Thread t : threads) {
            t.start();
        }
        for (Thread t : threads) {
            t.join();
        }
        return maxInside > 1 ? "overlap" : "ok";
    }
}
