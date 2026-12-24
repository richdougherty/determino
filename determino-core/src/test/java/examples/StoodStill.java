package examples;

/** Finds time standing still over more steps than fairness lets it: only a run made without fairness does. */
public class StoodStill {
    static volatile int x;

    public static String run(int steps) {
        Thread sleeper = new Thread(() -> {
            try {
                Thread.sleep(10_000);
            } catch (InterruptedException e) {
                // Ends.
            }
        });
        sleeper.setDaemon(true);
        sleeper.start();
        Thread.yield();
        long start = System.nanoTime();
        for (int i = 0; i < steps; i++) {
            x = i;
        }
        return System.nanoTime() == start ? "still" : "moved";
    }
}
