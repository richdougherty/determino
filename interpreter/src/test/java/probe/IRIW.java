package probe;

/** Independent reads of independent writes, plain fields: "1,0,1,0" has the two readers see the two writes in opposite orders. */
public class IRIW {
    static int x, y, r1, r2, r3, r4;

    public static Object run() throws InterruptedException {
        Thread a = new Thread(() -> x = 1);
        Thread b = new Thread(() -> y = 1);
        Thread c = new Thread(() -> {
            r1 = x;
            r2 = y;
        });
        Thread d = new Thread(() -> {
            r3 = y;
            r4 = x;
        });
        a.start();
        b.start();
        c.start();
        d.start();
        a.join();
        b.join();
        c.join();
        d.join();
        return r1 + "," + r2 + "," + r3 + "," + r4;
    }
}
