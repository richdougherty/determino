package examples;

/** Threads for scripts that hold one thread while time passes for the others. */
public class HeldTime {
    static volatile int x;
    static volatile boolean flag;

    /** "s" sleeps 1 s while the script holds "h" before its writes: s must see x == 0. */
    public static String sleepWhileHeld() throws Exception {
        Thread h = new Thread(() -> {
            x = 1;
            x = 2;
        }, "h");
        Thread s = new Thread(() -> {
            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                return;
            }
            x = x + 10;
        }, "s");
        h.start();
        s.start();
        s.join();
        h.join();
        return "x=" + x;
    }

    /** "w" polls until "h" sets the flag: holding h starves w, and only a held-time limit ends it. */
    public static String pollForHeld() throws Exception {
        Thread h = new Thread(() -> flag = true, "h");
        Thread w = new Thread(() -> {
            try {
                while (!flag) {
                    Thread.sleep(100);
                }
            } catch (InterruptedException e) {
                return;
            }
            x = 5;
        }, "w");
        h.start();
        w.start();
        w.join();
        h.join();
        return "x=" + x;
    }

    /**
     * "p" starts "c"; main sleeps 1 s and reports what c has done by then. A script waiting for c
     * while holding p must run p (only p can start c), not let main's second pass.
     */
    public static String startedByHeld() throws Exception {
        Thread p = new Thread(() -> {
            Thread c = new Thread(() -> x = 7, "c");
            c.start();
            try {
                c.join();
            } catch (InterruptedException e) {
                return;
            }
        }, "p");
        p.start();
        Thread.sleep(1000);
        int seen = x;
        p.join();
        return "x=" + seen;
    }

    /**
     * "busy" counts to 100,000, with no wait; "bystander" notes how far it has got. "h" notes it too: held, it must see it
     * done.
     */
    public static String busyWhileHeld() throws Exception {
        int[] seen = new int[2];
        Thread h = new Thread(() -> seen[0] = x, "h");
        Thread busy = new Thread(
                () -> {
                    for (int i = 1; i <= 100_000; i++) {
                        x = i;
                    }
                },
                "busy");
        Thread bystander = new Thread(() -> seen[1] = x, "bystander");
        h.start();
        busy.start();
        bystander.start();
        h.join();
        busy.join();
        bystander.join();
        return "h saw " + seen[0] + ", the bystander " + seen[1];
    }

    /** "t" does one write and ends; main keeps time moving for ever, like a pool's housekeeper. */
    public static String tickForever() throws Exception {
        Thread t = new Thread(() -> x = 3, "t");
        t.start();
        while (true) {
            Thread.sleep(1000);
        }
    }
}
