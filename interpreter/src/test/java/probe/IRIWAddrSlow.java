package probe;

import nz.rd.determino.guest.Search;

/**
 * As IRIWAddr, but each writer has plain work after its store and the readers are started first. A thread's ending
 * begins with a sync, which brings its writes to every thread; in IRIWAddr that is the writer's very next step, so
 * its write is at some threads and not at others only for a moment. Here that lasts. "1,0,1,0" as there.
 */
public class IRIWAddrSlow {
    static final int[] x = new int[1], y = new int[1];
    static final int[] workA = new int[40], workB = new int[40];
    static int r1, r2, r3, r4;

    public static Object run() throws InterruptedException {
        Thread a = new Thread(() -> {
            x[0] = 1;
            for (int k = 0; k < workA.length; k++) {
                workA[k] = k;
            }
        });
        Thread b = new Thread(() -> {
            y[0] = 1;
            for (int k = 0; k < workB.length; k++) {
                workB[k] = k;
            }
        });
        Thread c = new Thread(() -> {
            int i = x[0];
            r1 = i;
            r2 = y[i ^ i];
        });
        Thread d = new Thread(() -> {
            int j = y[0];
            r3 = j;
            r4 = x[j ^ j];
        });
        Search.from();
        c.start();
        d.start();
        a.start();
        b.start();
        a.join();
        b.join();
        c.join();
        d.join();
        Search.until();
        return r1 + "," + r2 + "," + r3 + "," + r4;
    }
}
