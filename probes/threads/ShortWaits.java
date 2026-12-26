// flags: ; seconds: 180
import java.util.Arrays;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/** How long a wait with a time limit takes by {@code nanoTime}, with nobody to wake it, and how often it ends early. */
public class ShortWaits {
    interface Wait {
        void of(long nanos) throws InterruptedException;
    }

    public static void main(String[] args) throws InterruptedException {
        Object lock = new Object();
        Semaphore none = new Semaphore(0);
        System.out.println("wait             asked us   early   least us  median us     99% us    most us");
        for (long nanos : new long[] {1_000, 50_000, 1_000_000, 1_500_000, 10_000_000, 20_000_000}) {
            if (nanos % 1_000_000 == 0) {
                measure("Thread.sleep(ms)", nanos, n -> Thread.sleep(n / 1_000_000));
                measure("Object.wait(ms)", nanos, n -> {
                    synchronized (lock) {
                        lock.wait(n / 1_000_000);
                    }
                });
            }
            measure("sleep(ms, ns)", nanos, n -> Thread.sleep(n / 1_000_000, (int) (n % 1_000_000)));
            measure("parkNanos", nanos, LockSupport::parkNanos);
            measure("tryAcquire", nanos, n -> none.tryAcquire(n, TimeUnit.NANOSECONDS));
        }
    }

    private static void measure(String what, long nanos, Wait wait) throws InterruptedException {
        long[] took = new long[200];
        int early = 0;
        for (int i = 0; i < took.length; i++) {
            long start = System.nanoTime();
            wait.of(nanos);
            took[i] = System.nanoTime() - start;
            early += took[i] < nanos ? 1 : 0;
        }
        Arrays.sort(took);
        System.out.printf("%-16s %8.1f %3d/%-3d %9.1f %10.1f %10.1f %10.1f%n", what, nanos / 1e3, early, took.length,
                took[0] / 1e3, took[took.length / 2] / 1e3, took[took.length * 99 / 100] / 1e3, took[took.length - 1] / 1e3);
    }
}
