package probe;

/** Independent reads of independent writes, volatile fields: "1,0,1,0" must not be. */
public class IRIWVolatile {
    static volatile int x, y;
    static int r1, r2, r3, r4;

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
