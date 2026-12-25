package probe.ctl;

/** Load buffering where each store's address is computed from the value read (always element 0): "1,1" never. */
public class LBAddr {
    static final int[] xs = new int[1], ys = new int[1];
    static int r1, r2;

    public static Object run() throws Exception {
        Thread a = new Thread(() -> {
            int i = xs[0];
            ys[i ^ i] = 1;
            r1 = i;
        });
        Thread b = new Thread(() -> {
            int j = ys[0];
            xs[j ^ j] = 1;
            r2 = j;
        });
        a.start();
        b.start();
        a.join();
        b.join();
        return r1 + "," + r2;
    }
}
