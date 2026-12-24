package nz.rd.determino;

/** Host code for tests: in determino's own package, so never rewritten. */
public final class HostThreads {
    private HostThreads() {}

    /** Runs {@code r} on a thread of the host's own, and waits for it. */
    public static void runOnHostThread(Runnable r) throws InterruptedException {
        Thread t = new Thread(r, "host-thread");
        t.start();
        t.join();
    }

    /** Runs {@code r} on a worker of the host's common pool, never on the caller, and waits for it for real. */
    public static void runOnTheHostsPool(Runnable r) throws InterruptedException {
        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.ForkJoinPool.commonPool().execute(() -> {
            try {
                r.run();
            } finally {
                done.countDown();
            }
        });
        done.await();
    }
}
