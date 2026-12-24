package examples.juc;

import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** {@code invokeAny} and {@code invokeAll}, with a time limit and without, called through the interface. */
public final class TimedInvokes {
    private TimedInvokes() {}

    /** The program's own pool: it has {@code AbstractExecutorService}'s, and runs each task as it comes. */
    private static final class Direct extends AbstractExecutorService {
        private boolean down;

        @Override
        public void execute(Runnable task) {
            task.run();
        }

        @Override
        public void shutdown() {
            down = true;
        }

        @Override
        public List<Runnable> shutdownNow() {
            down = true;
            return List.of();
        }

        @Override
        public boolean isShutdown() {
            return down;
        }

        @Override
        public boolean isTerminated() {
            return down;
        }

        @Override
        public boolean awaitTermination(long time, TimeUnit unit) {
            return down;
        }
    }

    private static String use(ExecutorService pool) throws Exception {
        List<Callable<String>> tasks = List.of(() -> "a", () -> "a");
        StringBuilder out = new StringBuilder(pool.invokeAny(tasks)).append(pool.invokeAny(tasks, 1, TimeUnit.SECONDS));
        for (Future<String> f : pool.invokeAll(tasks)) {
            out.append(f.get());
        }
        for (Future<String> f : pool.invokeAll(tasks, 1, TimeUnit.SECONDS)) {
            out.append(f.get());
        }
        pool.shutdown();
        return out.append(pool.awaitTermination(1, TimeUnit.SECONDS)).toString();
    }

    public static String fixed() throws Exception {
        return use(Executors.newFixedThreadPool(2));
    }

    public static String single() throws Exception {
        return use(Executors.newSingleThreadExecutor());
    }

    public static String scheduled() throws Exception {
        return use(Executors.newScheduledThreadPool(1));
    }

    public static String forkJoin() throws Exception {
        return use(new ForkJoinPool(2));
    }

    public static String virtual() throws Exception {
        return use(Executors.newVirtualThreadPerTaskExecutor());
    }

    public static String own() throws Exception {
        return use(new Direct());
    }
}
