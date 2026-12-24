package examples.spin;

/**
 * A worker that is interrupted and keeps the interrupt, as it should: from then on each of its waits ends at once, and
 * it goes round until another thread, after a time, says stop.
 */
public class KeptInterrupt {
    static volatile boolean stop;

    interface Wait {
        void once() throws InterruptedException;
    }

    private static String until(Wait wait) throws InterruptedException {
        Thread worker = new Thread(() -> {
            while (!stop) {
                try {
                    wait.once();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        });
        worker.start();
        worker.interrupt();
        Thread.sleep(5_000);
        stop = true;
        worker.join();
        return "stopped";
    }

    public static String sleeping() throws InterruptedException {
        return until(() -> Thread.sleep(10));
    }

    public static String joining() throws InterruptedException {
        Thread main = Thread.currentThread();
        return until(() -> main.join(10));
    }

    public static String waiting() throws InterruptedException {
        Object lock = new Object();
        return until(() -> {
            synchronized (lock) {
                lock.wait(10);
            }
        });
    }

    /** It works towards an end of its own: no wait for anyone. */
    public static String counting() throws InterruptedException {
        Thread.currentThread().interrupt();
        int turns = 0;
        while (turns < 500) {
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                turns++;
                Thread.currentThread().interrupt();
            }
        }
        return turns + " turns";
    }
}
