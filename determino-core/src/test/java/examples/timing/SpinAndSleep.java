package examples.timing;

/**
 * One thread polls the clock for 2 s (a busy loop: with clock reads that cost time, time passes);
 * another sleeps 50 ms. The sleeper should wake about 50 ms in, not when the spinner stops.
 */
public class SpinAndSleep {
    public static void main(String[] args) throws Exception {
        long start = System.nanoTime();
        long[] woke = new long[1];
        Thread sleeper = new Thread(() -> {
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                return;
            }
            woke[0] = (System.nanoTime() - start) / 1_000_000;
        }, "sleeper");
        sleeper.start();
        while (System.nanoTime() - start < 2_000_000_000L) {
            // busy
        }
        sleeper.join();
        System.out.println(woke[0] < 500 ? "woke on time" : "woke " + woke[0] + " ms in");
    }
}
