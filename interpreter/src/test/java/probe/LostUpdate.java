package probe;

/** The bug CasCounter doesn't have: two threads add one to a volatile field without a lock. "1" is the lost update. */
public class LostUpdate {
    static volatile int n;

    public static Object run() throws InterruptedException {
        Runnable add = () -> n = n + 1;
        Thread a = new Thread(add), b = new Thread(add);
        a.start();
        b.start();
        a.join();
        b.join();
        return String.valueOf(n);
    }
}
