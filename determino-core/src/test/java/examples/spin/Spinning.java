package examples.spin;

/** Waiting for a deadline, three ways, with a worker busy meanwhile. */
public final class Spinning {
    private Spinning() {}

    static volatile int done;

    private static Thread worker() {
        Thread t = new Thread(() -> {
            for (int i = 0; i < 200; i++) {
                done++;
            }
        }, "worker");
        t.start();
        return t;
    }

    /** A timed join on a worker that is busy, not stuck: does the timeout ever beat the work? */
    public static String timedJoin() throws InterruptedException {
        Thread w = worker();
        w.join(1);
        return w.isAlive() ? "timed out with work to do" : "joined";
    }

    /** Spins, with a hint, until 5 ms have passed. */
    public static String hinted() {
        long until = System.nanoTime() + 5_000_000;
        while (System.nanoTime() < until) {
            Thread.onSpinWait();
        }
        return "waited";
    }

    /** Spins, with no hint, until 5 ms have passed. */
    public static String bare() {
        long until = System.nanoTime() + 5_000_000;
        while (System.nanoTime() < until) {
            // Nothing: a spin loop without a hint.
        }
        return "waited";
    }
}
