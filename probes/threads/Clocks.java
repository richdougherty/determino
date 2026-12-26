// flags: ; seconds: 120
import java.time.Instant;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;

/** The steps in which System.nanoTime, Instant.now and System.currentTimeMillis go forward, and what a call costs alone and beside others. */
public class Clocks {
    private static final int CALLS = 5_000_000;

    interface Clock {
        long read();
    }

    public static void main(String[] args) throws InterruptedException {
        steps("nanoTime", System::nanoTime);
        steps("Instant.now", () -> {
            Instant now = Instant.now();
            return now.getEpochSecond() * 1_000_000_000 + now.getNano();
        });
        steps("currentTimeMillis", () -> System.currentTimeMillis() * 1_000_000);
        for (int threads : new int[] {1, 2, 3, 4}) {
            System.out.printf("nanoTime in %d threads at once: %.1f ns a call in each%n", threads, cost(threads));
        }
    }

    private static void steps(String what, Clock clock) {
        TreeMap<Long, Integer> steps = new TreeMap<>();
        long before = clock.read();
        int same = 0, back = 0;
        for (int i = 0; i < CALLS; i++) {
            long now = clock.read();
            if (now == before) same++;
            else if (now < before) back++;
            else steps.merge(now - before, 1, Integer::sum);
            before = now;
        }
        StringBuilder smallest = new StringBuilder();
        steps.entrySet().stream().limit(8).forEach(e -> smallest.append(" ").append(e.getKey()).append(" ns=").append(e.getValue()));
        System.out.println(what + ", " + CALLS + " calls: the same time " + same + ", back " + back + ", smallest steps" + smallest);
    }

    private static double cost(int threads) throws InterruptedException {
        CountDownLatch ready = new CountDownLatch(threads);
        long[] took = new long[threads];
        Thread[] all = new Thread[threads];
        for (int t = 0; t < threads; t++) {
            int me = t;
            all[t] = new Thread(() -> {
                ready.countDown();
                while (ready.getCount() > 0) Thread.onSpinWait();
                long start = System.nanoTime(), last = 0;
                for (int i = 0; i < CALLS; i++) last = System.nanoTime();
                took[me] = last - start;
            });
            all[t].start();
        }
        long sum = 0;
        for (int t = 0; t < threads; t++) {
            all[t].join();
            sum += took[t];
        }
        return (double) sum / threads / CALLS;
    }
}
