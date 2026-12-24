package examples.classic;

/**
 * A bug that needs one thread to run a long stretch uninterrupted: A briefly sets a flag (a
 * one-step window), and B only sees it if B does all twenty units of its work, then its read,
 * while A sits inside that window. Uniform random switching almost never manages that (A gets
 * a chance to close the window at each of B's steps); PCT finds it routinely.
 */
public final class Window {
    private static volatile int flag;
    private static volatile int work;

    public static String scenario(String unused) throws InterruptedException {
        int[] seen = new int[1];
        Thread b = new Thread(() -> {
            for (int i = 0; i < 20; i++) {
                work++; // Each a scheduling point.
            }
            seen[0] = flag;
        }, "b");
        Thread a = new Thread(() -> {
            flag = 1;
            flag = 0;
        }, "a");
        b.start();
        a.start();
        a.join();
        b.join();
        return "seen=" + seen[0];
    }
}
