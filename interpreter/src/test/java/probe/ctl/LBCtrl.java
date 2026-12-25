package probe.ctl;

/** Load buffering where each store is under a branch on the value read: "1,1" would be a value from nowhere. Never. */
public class LBCtrl {
    static int x, y;

    public static Object run() throws Exception {
        Thread a = new Thread(() -> {
            if (x == 1) {
                y = 1;
            }
        });
        Thread b = new Thread(() -> {
            if (y == 1) {
                x = 1;
            }
        });
        a.start();
        b.start();
        a.join();
        b.join();
        return x + "," + y;
    }
}
