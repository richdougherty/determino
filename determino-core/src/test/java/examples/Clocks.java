package examples;

import java.time.Instant;

public class Clocks {
    public static void main(String[] args) throws InterruptedException {
        long t0 = System.nanoTime();
        Thread.sleep(1500);
        long t1 = System.nanoTime();
        System.out.println("slept " + (t1 - t0) / 1_000_000 + "ms");
        System.out.println("now " + Instant.now());
    }
}
