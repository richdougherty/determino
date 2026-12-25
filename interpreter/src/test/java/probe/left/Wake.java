package probe.left;

import java.util.concurrent.locks.LockSupport;

/** Two threads whose waits end at the same moment: either may go first, and both may be between their steps. */
public class Wake {
    static volatile int first;

    private static Object two(Runnable x, Runnable y) throws Exception {
        Thread a = new Thread(x);
        Thread b = new Thread(y);
        a.start();
        b.start();
        a.join();
        b.join();
        return "" + first;
    }

    private static void nap(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }
    }

    private static void add() {
        int x = first;
        first = x + 1;
    }

    /** 1 is a lost update. */
    public static Object sleeps() throws Exception {
        return two(() -> {
            nap(10);
            add();
        }, () -> {
            nap(10);
            add();
        });
    }

    public static Object parks() throws Exception {
        return two(() -> {
            LockSupport.parkNanos(1_000_000);
            add();
        }, () -> {
            LockSupport.parkNanos(1_000_000);
            add();
        });
    }

    /** One wait is a little longer: only with some slack do they end together. */
    public static Object almost() throws Exception {
        return two(() -> {
            LockSupport.parkNanos(1_000_000);
            add();
        }, () -> {
            LockSupport.parkNanos(1_020_000);
            add();
        });
    }
}
