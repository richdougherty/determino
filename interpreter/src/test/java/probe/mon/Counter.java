package probe.mon;

/** Two threads add one to a plain field under one monitor: 2, whatever the monitor's entry and exit order. */
public class Counter {
    static int n;

    public static Object run() throws Exception {
        Object m = new Object();
        Runnable add = () -> {
            synchronized (m) {
                n++;
            }
        };
        Thread a = new Thread(add), b = new Thread(add);
        a.start();
        b.start();
        a.join();
        b.join();
        synchronized (m) {
            return "" + n;
        }
    }
}
