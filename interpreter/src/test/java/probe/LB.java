package probe;

/** Load buffering, plain fields: "1,1" needs each read to see a store that comes after it in the other thread. */
public class LB {
    static int x, y, r1, r2;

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
