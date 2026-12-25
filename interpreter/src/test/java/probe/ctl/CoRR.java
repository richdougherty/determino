package probe.ctl;

/** Two reads of one place by one thread never go back in time: "1,0" never. */
public class CoRR {
    static int x, r1, r2;

    public static Object run() throws Exception {
        Thread w = new Thread(() -> x = 1);
        Thread r = new Thread(() -> {
            int a = x;
            int b = x;
            r1 = a;
            r2 = b;
        });
        w.start();
        r.start();
        w.join();
        r.join();
        return r1 + "," + r2;
    }
}
