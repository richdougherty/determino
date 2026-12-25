package probe;

/** Load buffering where each store is of the value read: "1,1" would be a value from nowhere, and no processor gives it. */
public class LBData {
    static int x, y, r1, r2;

    public static Object run() throws InterruptedException {
        Thread a = new Thread(() -> {
            r1 = x;
            y = r1;
        });
        Thread b = new Thread(() -> {
            r2 = y;
            x = r2;
        });
        a.start();
        b.start();
        a.join();
        b.join();
        return r1 + "," + r2;
    }
}
