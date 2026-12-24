package examples.scopes;

import examples.scopes.lib.Checksum;

/**
 * The code under test: a racy check-then-act on a plain field, between two threads that each also call a library
 * ({@link Checksum}) whose arrays and statistic don't matter. {@code "lost"} is the bug: one thread's update
 * overwrote the other's.
 */
public class LostUpdate {
    static int total;

    public static String run() throws InterruptedException {
        Thread a = new Thread(() -> add(1));
        Thread b = new Thread(() -> add(2));
        a.start();
        b.start();
        a.join();
        b.join();
        return total == Checksum.of(1) + Checksum.of(2) ? "ok" : "lost";
    }

    static void add(int seed) {
        int sum = Checksum.of(seed);
        int t = total;
        total = t + sum;
    }
}
