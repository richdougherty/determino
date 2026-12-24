package examples;

import java.util.concurrent.atomic.AtomicInteger;

/** P decrements, then gives back with incrementAndGet; R reads in between if P is held about to give back. */
public class AtomicSite {
    static final AtomicInteger state = new AtomicInteger();

    static void rDone() {
        state.get();
    }

    public static String run() throws InterruptedException {
        state.set(0);
        int[] seen = {99};
        Thread p = new Thread(() -> {
            state.decrementAndGet();
            state.incrementAndGet();
        }, "P");
        Thread r = new Thread(() -> {
            seen[0] = state.get();
            rDone();
        }, "R");
        p.start();
        r.start();
        p.join();
        r.join();
        return "R saw " + seen[0];
    }
}
