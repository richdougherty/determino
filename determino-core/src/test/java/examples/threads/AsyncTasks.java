package examples.threads;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.Future;

/** Two tasks that the common pool runs, with nothing said about the machine. */
public final class AsyncTasks {
    private AsyncTasks() {}

    private static class Count {
        int n;
    }

    /** Both add one, and the program forgot that they run at the same time. */
    public static String countedByTwo() {
        Count count = new Count();
        CompletableFuture<Void> a = CompletableFuture.runAsync(() -> count.n++);
        CompletableFuture<Void> b = CompletableFuture.runAsync(() -> count.n++);
        a.join();
        b.join();
        return "count=" + count.n;
    }

    /** The same, given to the pool itself. */
    public static String submittedCount() throws Exception {
        Count count = new Count();
        Future<?> a = ForkJoinPool.commonPool().submit(() -> {
            count.n++;
        });
        Future<?> b = ForkJoinPool.commonPool().submit(() -> {
            count.n++;
        });
        a.get();
        b.get();
        return "count=" + count.n;
    }

    /** The first waits for the second. */
    public static String oneWaitsForTheOther() {
        CountDownLatch done = new CountDownLatch(1);
        CompletableFuture<Void> a = CompletableFuture.runAsync(() -> {
            try {
                done.await();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        });
        CompletableFuture<Void> b = CompletableFuture.runAsync(done::countDown);
        a.join();
        b.join();
        return "both";
    }

    /** The same, given to the pool itself. */
    public static String oneSubmittedWaitsForTheOther() throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        Future<?> a = ForkJoinPool.commonPool().submit(() -> {
            done.await();
            return null;
        });
        ForkJoinPool.commonPool().submit(done::countDown);
        a.get();
        return "both";
    }
}
