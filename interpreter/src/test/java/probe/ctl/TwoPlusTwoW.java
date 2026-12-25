package probe.ctl;

/** 2+2W: each thread's first store left as the last word on both places ("1,1") needs a thread's stores out of order. */
public class TwoPlusTwoW {
    static int x, y;

    public static Object run() throws Exception {
        Thread a = new Thread(() -> {
            x = 1;
            y = 2;
        });
        Thread b = new Thread(() -> {
            y = 1;
            x = 2;
        });
        a.start();
        b.start();
        a.join();
        b.join();
        return x + "," + y;
    }
}
