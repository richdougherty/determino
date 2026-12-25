package probe;

import java.lang.invoke.VarHandle;
import nz.rd.determino.guest.Search;

/**
 * As IRIWAddrSlow with a load-load fence between each reader's loads: lwsync in HotSpot's compiled code on POWER (sync
 * in its interpreter). An lwsync keeps a thread's own accesses in order and carries what the thread had seen along
 * with its later writes; a reader writes nothing the other reads, so "1,0,1,0" stays (IRIW+lwsyncs: allowed on POWER).
 */
public class IRIWAddrLwsync {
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
            VarHandle.loadLoadFence();
            r2 = y[i ^ i];
        });
        Thread d = new Thread(() -> {
            int j = y[0];
            r3 = j;
            VarHandle.loadLoadFence();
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
