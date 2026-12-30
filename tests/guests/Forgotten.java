import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;

/** Threads that nobody can wake any more, and some that somebody could. */
class Forgotten {
    static final LinkedBlockingQueue<String> orders = new LinkedBlockingQueue<>();

    static void asks() {
        CompletableFuture<String> answer = new CompletableFuture<>();
        try {
            if (orders.size() > 5) {
                orders.add(answer.toString());
            }
            throw new IllegalStateException("refused");
        } catch (IllegalStateException e) {
            // It should complete the future.
        }
        answer.join();
    }

    static void takes() {
        try {
            orders.take();
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    static void runsAPool() {
        ExecutorService pool = Executors.newFixedThreadPool(1);
        pool.execute(() -> {});
    }

    public static void main(String[] args) throws Exception {
        Thread asks = new Thread(Forgotten::asks, "asks");
        asks.start();
        new Thread(Forgotten::takes, "takes").start();
        runsAPool();
        asks.join();
    }
}
