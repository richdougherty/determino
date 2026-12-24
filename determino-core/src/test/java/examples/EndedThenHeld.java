package examples;

/** A ends at once; S is held at {@code site} for the next step; Z sleeps 5 s. S should go on at once. */
public class EndedThenHeld {
    static volatile int x;

    static void site() {
        x++;
    }

    public static String run() throws InterruptedException {
        long t0 = System.nanoTime();
        Thread z = new Thread(() -> {
            try {
                Thread.sleep(5000);
            } catch (InterruptedException e) {
                // ends
            }
        }, "Z");
        z.setDaemon(true);
        z.start();
        long[] sAt = {-1};
        Thread a = new Thread(() -> x++, "A");
        Thread s = new Thread(() -> {
            site();
            sAt[0] = System.nanoTime();
        }, "S");
        s.start();
        a.start();
        s.join();
        a.join();
        return "S went on after " + (sAt[0] - t0) / 1_000_000 + " ms";
    }
}
