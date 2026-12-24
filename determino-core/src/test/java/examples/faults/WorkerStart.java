package examples.faults;

/**
 * A hand-rolled pool that counts live workers so it can wait for them all to finish. Starting a
 * thread can fail ({@code OutOfMemoryError: unable to create native thread}); counting the worker
 * before starting it, without undoing that on failure, leaves a worker that never ends.
 */
public final class WorkerStart {
    public enum Bug {
        NONE,
        /** {@code live++} then {@code start()}, with no rollback when the start fails. */
        COUNT_BEFORE_START
    }

    private final Bug bug;
    private int live;
    private int done;

    private WorkerStart(Bug bug) {
        this.bug = bug;
    }

    void spawn(Runnable task) {
        Thread t = new Thread(() -> {
            try {
                task.run();
            } finally {
                synchronized (this) {
                    live--;
                    done++;
                    notifyAll();
                }
            }
        });
        synchronized (this) {
            live++;
        }
        if (bug == Bug.COUNT_BEFORE_START) {
            t.start();
            return;
        }
        try {
            t.start();
        } catch (Throwable e) {
            synchronized (this) {
                live--;
            }
            throw e;
        }
    }

    synchronized void awaitIdle() throws InterruptedException {
        while (live > 0) {
            wait();
        }
    }

    public static String scenario(String bug) throws InterruptedException {
        WorkerStart pool = new WorkerStart(Bug.valueOf(bug));
        int failed = 0;
        for (int i = 0; i < 3; i++) {
            try {
                pool.spawn(() -> {});
            } catch (OutOfMemoryError e) {
                failed++; // Shed the load and carry on.
            }
        }
        pool.awaitIdle();
        synchronized (pool) {
            return pool.done + failed == 3 ? "ok" : "done=" + pool.done + " failed=" + failed;
        }
    }
}
