package probe;

import nz.rd.determino.guest.Search;

/**
 * Independent reads of independent writes where each reader's second load takes its address from the first's value
 * (i ^ i is 0, but only once i is known): "1,0,1,0" still has the two readers see the two writes in opposite orders,
 * and now no reader can have done its loads out of order. Only a memory where a write reaches each thread separately
 * gives it.
 */
public class IRIWAddr {
    static final int[] x = new int[1], y = new int[1];
    static int r1, r2, r3, r4;

    public static Object run() throws InterruptedException {
        Thread a = new Thread(() -> x[0] = 1);
        Thread b = new Thread(() -> y[0] = 1);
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
        a.start();
        b.start();
        c.start();
        d.start();
        a.join();
        b.join();
        c.join();
        d.join();
        Search.until();
        return r1 + "," + r2 + "," + r3 + "," + r4;
    }
}
