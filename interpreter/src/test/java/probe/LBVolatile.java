package probe;

/** Load buffering with volatile fields: "1,1" must not be found on any platform. */
public class LBVolatile {
    static volatile int x, y;
    static int r1, r2;

    public static Object run() throws InterruptedException {
        Thread a = new Thread(() -> {
            r1 = x;
            y = 1;
        });
        Thread b = new Thread(() -> {
            r2 = y;
            x = 1;
        });
        a.start();
        b.start();
        a.join();
        b.join();
        return r1 + "," + r2;
    }
}
