package probe;

import java.lang.invoke.VarHandle;
import nz.rd.determino.guest.Search;

/**
 * As IRIWAddrSlow with a full fence between each reader's loads: sync on POWER. A sync is passed only when it is in
 * every thread's list, behind what its thread had seen, so one of the readers' second loads sees the other write:
 * "1,0,1,0" must not be (IRIW+syncs: forbidden on POWER).
 */
public class IRIWAddrSync {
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
            VarHandle.fullFence();
            r2 = y[i ^ i];
        });
        Thread d = new Thread(() -> {
            int j = y[0];
            r3 = j;
            VarHandle.fullFence();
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
