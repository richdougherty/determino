package probe.ctl;

import java.lang.invoke.VarHandle;

/**
 * Message passing, the writer's stores kept in order by a store barrier, the reader's second load under a branch on
 * its first: a branch does not order a later load, so "1,0" is allowed on AArch64 and POWER, never on x86-64.
 */
public class MPFenceCtrl {
    static int data, ready, r1 = -1, r2 = -1;

    public static Object run() throws Exception {
        Thread w = new Thread(() -> {
            data = 1;
            VarHandle.storeStoreFence();
            ready = 1;
        });
        Thread r = new Thread(() -> {
            int a = ready;
            if (a == 1) {
                r2 = data;
            }
            r1 = a;
        });
        w.start();
        r.start();
        w.join();
        r.join();
        return r1 + "," + r2;
    }
}
