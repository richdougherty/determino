package examples.juc;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Handing results back from asynchronous tasks. {@code Future.get} and {@code join} both give a
 * happens-before edge from the task; a sleep or a shared unsynchronised list gives none.
 */
public final class FutureHandoff {
    public enum Bug {
        NONE,
        /** The task writes a plain field; the caller sleeps "long enough" and reads it. */
        SLEEP_INSTEAD_OF_GET,
        /** Async tasks all add to one {@code ArrayList}: lost adds, or a broken list. */
        SHARED_LIST,
        /** Waits on the futures but never for the last one. */
        MISSED_FUTURE
    }

    static int result;

    public static String scenario(String bug) throws Exception {
        Bug b = Bug.valueOf(bug);
        result = 0;
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> f = pool.submit(() -> {
                result = 6 * 7;
            });
            if (b == Bug.SLEEP_INSTEAD_OF_GET) {
                Thread.sleep(1000);
            } else {
                f.get();
            }
            int first = result;

            List<Integer> squares = new ArrayList<>();
            List<CompletableFuture<?>> futures = new ArrayList<>();
            List<CompletableFuture<Integer>> values = new ArrayList<>();
            for (int i = 1; i <= 3; i++) {
                int n = i;
                if (b == Bug.SHARED_LIST || b == Bug.MISSED_FUTURE) {
                    futures.add(CompletableFuture.runAsync(() -> {
                        synchronized (squares) {
                            if (b == Bug.MISSED_FUTURE) {
                                squares.add(n * n);
                            }
                        }
                        if (b == Bug.SHARED_LIST) {
                            squares.add(n * n);
                        }
                    }, pool));
                } else {
                    values.add(CompletableFuture.supplyAsync(() -> n * n, pool));
                }
            }
            if (b == Bug.MISSED_FUTURE) {
                futures.remove(futures.size() - 1);
            }
            CompletableFuture.allOf(futures.toArray(new CompletableFuture<?>[0])).join();
            for (CompletableFuture<Integer> v : values) {
                squares.add(v.join());
            }
            int sum;
            synchronized (squares) {
                sum = squares.stream().mapToInt(Integer::intValue).sum();
            }
            return "first=" + first + " sum=" + sum;
        } finally {
            pool.shutdown();
        }
    }
}
