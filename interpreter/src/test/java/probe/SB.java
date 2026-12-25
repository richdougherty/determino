package probe;

/** Store buffering, plain fields: each thread stores to its own and reads the other's. "0,0" needs a store to wait behind a read. */
public class SB {
    static int x, y, r1, r2;

    public static Object run() throws InterruptedException {
        Thread a = new Thread(() -> {
            x = 1;
            r1 = y;
        });
        Thread b = new Thread(() -> {
            y = 1;
            r2 = x;
        });
        a.start();
        b.start();
        a.join();
        b.join();
        return r1 + "," + r2;
    }
}
