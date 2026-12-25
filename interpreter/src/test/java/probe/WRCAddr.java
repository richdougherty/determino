package probe;

import nz.rd.determino.guest.Search;

/**
 * Write to read causality with addresses: a writes x; b reads x and then writes y at an address taken from what it
 * read; c reads y and then x at an address taken from what it read. "1,1,0": b saw a's write, c saw b's and then not
 * a's. No thread can have done its accesses out of order, so only a memory where a's write reaches b before it reaches
 * c gives it (WRC+addrs: allowed on POWER, not on a processor with one memory). The writers have plain work after
 * their stores and the reader is started first, for the reason IRIWAddrSlow gives.
 */
public class WRCAddr {
    static final int[] x = new int[1], y = new int[1];
    static final int[] workA = new int[40], workB = new int[40];
    static int r1, r2, r3;

    public static Object run() throws InterruptedException {
        Thread a = new Thread(() -> {
            x[0] = 1;
            for (int k = 0; k < workA.length; k++) {
                workA[k] = k;
            }
        });
        Thread b = new Thread(() -> {
            int i = x[0];
            r1 = i;
            y[i ^ i] = 1;
            for (int k = 0; k < workB.length; k++) {
                workB[k] = k;
            }
        });
        Thread c = new Thread(() -> {
            int j = y[0];
            r2 = j;
            r3 = x[j ^ j];
        });
        Search.from();
        c.start();
        b.start();
        a.start();
        a.join();
        b.join();
        c.join();
        Search.until();
        return r1 + "," + r2 + "," + r3;
    }
}
