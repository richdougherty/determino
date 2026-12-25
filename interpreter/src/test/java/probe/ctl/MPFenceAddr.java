package probe.ctl;

import java.lang.invoke.VarHandle;

/** As MPFenceCtrl, but the second load's address comes from the first: the loads stay in order. "1,0" never. */
public class MPFenceAddr {
    static final int[] cells = new int[2];
    static int index, r1 = -1, r2 = -1;

    public static Object run() throws Exception {
        Thread w = new Thread(() -> {
            cells[1] = 1;
            VarHandle.storeStoreFence();
            index = 1;
        });
        Thread r = new Thread(() -> {
            int i = index;
            r2 = cells[i];
            r1 = i;
        });
        w.start();
        r.start();
        w.join();
        r.join();
        return r1 + "," + r2;
    }
}
