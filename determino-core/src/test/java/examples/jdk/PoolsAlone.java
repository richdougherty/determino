package examples.jdk;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ForkJoinPool;

/** A pool and a future, for a run that brings one class of java.util.concurrent inside by name, not the package. */
public class PoolsAlone {
    public static String pool() throws Exception {
        ForkJoinPool pool = new ForkJoinPool(2);
        try {
            return "" + pool.submit(() -> 7).get();
        } finally {
            pool.shutdown();
        }
    }

    public static String future() {
        return "" + CompletableFuture.supplyAsync(() -> 7).join();
    }
}
