package probe.mon;

/**
 * Store buffering through a monitor the thread already holds: each thread, inside a block on its own monitor, stores
 * to one plain field and then, in a nested block on the same monitor, reads the other. On JDK 25 the nested entry
 * touches only the thread's lock stack, so on x86-64 both can read 0; on 21 the entry's compare-and-swap still runs
 * and orders them (spec/monitor-states.md, seen on x86-64: 33,939 of 2,000,000 rounds on 25, none on 21).
 */
public class NestedSB {
    static int x, y, r1, r2;

    public static Object run() throws Exception {
        Object m1 = new Object(), m2 = new Object();
        Thread a = new Thread(() -> {
            synchronized (m1) {
                x = 1;
                synchronized (m1) {
                    r1 = y;
                }
            }
        });
        Thread b = new Thread(() -> {
            synchronized (m2) {
                y = 1;
                synchronized (m2) {
                    r2 = x;
                }
            }
        });
        a.start();
        b.start();
        a.join();
        b.join();
        return r1 + "," + r2;
    }
}
