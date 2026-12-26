// flags: ; seconds: 240
import java.util.Arrays;
import java.util.concurrent.locks.LockSupport;

/** Do short timed waits get shorter while another thread waits in its own way? And how is one processor's time shared between threads of different priority? */
public class Ticks {
    static volatile boolean stop;

    interface Wait { void once() throws InterruptedException; }

    public static void main(String[] args) throws Exception {
        waits("alone", null);
        waits("another in sleep(7) again and again", () -> Thread.sleep(7));
        waits("another in sleep(10) again and again", () -> Thread.sleep(10));
        waits("another in sleep(100_000)", () -> Thread.sleep(100_000));
        Object lock = new Object();
        waits("another in wait() without a limit", () -> {
            synchronized (lock) {
                lock.wait();
            }
        });
        waits("another in park() without a limit", LockSupport::park);
        waits("alone again", null);
        shares();
        System.exit(0);
    }

    static void waits(String how, Wait other) throws Exception {
        stop = false;
        Thread t = other == null ? null : new Thread(() -> {
            try {
                while (!stop) {
                    other.once();
                }
            } catch (InterruptedException e) {
                // It is told to end so.
            }
        });
        if (t != null) {
            t.start();
        }
        Thread.sleep(200);
        System.out.println(how + ": parkNanos(100_000) " + middle(() -> LockSupport.parkNanos(100_000))
                + "; parkNanos(3_000_000) " + middle(() -> LockSupport.parkNanos(3_000_000))
                + "; sleep(1) " + middle(() -> Thread.sleep(1)) + "; sleep(10) " + middle(() -> Thread.sleep(10)));
        stop = true;
        if (t != null) {
            t.interrupt();
            LockSupport.unpark(t);
            t.join();
        }
    }

    /** The shortest, the middle and the longest of 200, in microseconds. */
    static String middle(Wait w) throws InterruptedException {
        long[] took = new long[200];
        for (int i = 0; i < took.length; i++) {
            long start = System.nanoTime();
            w.once();
            took[i] = (System.nanoTime() - start) / 1000;
        }
        Arrays.sort(took);
        return took[0] + " " + took[100] + " " + took[199] + " us";
    }

    /** Twice as many busy threads as processors, half of them with priority 1 and half with 10. */
    static void shares() throws Exception {
        int n = Runtime.getRuntime().availableProcessors();
        long[] turns = new long[2 * n];
        Thread[] all = new Thread[2 * n];
        stop = false;
        for (int i = 0; i < all.length; i++) {
            int me = i;
            all[i] = new Thread(() -> {
                long k = 0;
                while (!stop) {
                    k++;
                }
                turns[me] = k;
            });
            all[i].setPriority(i % 2 == 0 ? 1 : 10);
        }
        for (Thread t : all) {
            t.start();
        }
        Thread.currentThread().setPriority(10);
        Thread.sleep(5000);
        stop = true;
        long low = 0, high = 0;
        for (int i = 0; i < all.length; i++) {
            all[i].join();
            if (i % 2 == 0) {
                low += turns[i];
            } else {
                high += turns[i];
            }
        }
        System.out.println(2 * n + " busy threads on " + n + " processors, half with priority 1, half with 10: the low ones did " + 100 * low / (low + high) + "% of the turns");
    }
}
