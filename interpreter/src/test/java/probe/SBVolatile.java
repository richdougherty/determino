package probe;

/** Store buffering with volatile fields: "0,0" must not be found on any platform. */
public class SBVolatile {
    static volatile int x, y;
    static int r1, r2;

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
