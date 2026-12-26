package examples.juc;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A producer thread submits work while the owner shuts the pool down. Shutting down before the
 * producer has finished rejects its late submissions; {@code shutdownNow} also drops queued work.
 */
public final class ShutdownRace {
    public enum Bug {
        NONE,
        /** Shuts down without waiting for the producer: later submissions are rejected. */
        NO_JOIN,
        /** Waits for the producer, but {@code shutdownNow} discards tasks still queued. */
        SHUTDOWN_NOW
    }

    public static String scenario(String bug) throws InterruptedException {
        Bug b = Bug.valueOf(bug);
        ExecutorService pool = Executors.newFixedThreadPool(1);
        AtomicInteger ran = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();
        Thread producer = new Thread(() -> {
            for (int i = 0; i < 3; i++) {
                try {
                    pool.execute(ran::incrementAndGet);
                } catch (RejectedExecutionException e) {
                    rejected.incrementAndGet();
                }
            }
        }, "producer");
        producer.start();
        if (b != Bug.NO_JOIN) {
            producer.join();
        }
        if (b == Bug.SHUTDOWN_NOW) {
            pool.shutdownNow();
        } else {
            pool.shutdown();
        }
        pool.awaitTermination(1, TimeUnit.MINUTES);
        producer.join();
        return "ran=" + ran.get() + " rejected=" + rejected.get();
    }
}
