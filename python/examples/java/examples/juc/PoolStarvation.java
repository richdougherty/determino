package examples.juc;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * A task that submits a subtask to its own pool and waits for it. With a free thread to run the
 * subtask that's fine; with none, every pool thread waits on work queued behind it: a thread
 * starvation deadlock (JCiP 8.1.1).
 */
public final class PoolStarvation {
    public enum Bug {
        NONE,
        /** One thread: the outer task holds it while waiting for the inner one. */
        SINGLE_THREAD
    }

    public static String scenario(String bug) throws Exception {
        Bug b = Bug.valueOf(bug);
        ExecutorService pool = b == Bug.SINGLE_THREAD ? Executors.newSingleThreadExecutor() : Executors.newFixedThreadPool(2);
        try {
            Future<String> outer = pool.submit(() -> {
                Future<String> inner = pool.submit(() -> "ok");
                return inner.get();
            });
            return outer.get();
        } finally {
            pool.shutdown();
        }
    }
}
