package probe.mon;

/**
 * Store buffering through a monitor's exit: each thread stores to one plain field inside a block on its own monitor
 * and reads the other after it, the monitors inflated first by a wait. On JDK 21 under C2 on x86-64 the exit of an inflated monitor is
 * a plain store with nothing after it, and both can read 0; not inflated, or on 25, the exit orders them
 * (spec/monitor-states.md, seen: 207,131 of 2,000,000 rounds, inflated, 21, C2; none otherwise).
 */
public class ExitSBInflated {
    static int x, y, r1, r2;

    public static Object run() throws Exception {
        Object m1 = new Object(), m2 = new Object();
        synchronized (m1) {
            m1.wait(1);
        }
        synchronized (m2) {
            m2.wait(1);
        }
        Thread a = new Thread(() -> {
            synchronized (m1) {
                x = 1;
            }
            r1 = y;
        });
        Thread b = new Thread(() -> {
            synchronized (m2) {
                y = 1;
            }
            r2 = x;
        });
        a.start();
        b.start();
        a.join();
        b.join();
        return r1 + "," + r2;
    }
}
