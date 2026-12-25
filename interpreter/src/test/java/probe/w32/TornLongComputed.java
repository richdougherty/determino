package probe.w32;

/**
 * As TornLong, but the value stored is not a constant in the code (it is what a call returned): a compiler that
 * stores a constant's words in another order (x86-32 C1: high first) stores this one low then high.
 */
public class TornLongComputed {
    static long x;
    static long seen;

    public static Object run() throws Exception {
        Thread w = new Thread(() -> x = minusOne());
        Thread r = new Thread(() -> seen = x);
        w.start();
        r.start();
        w.join();
        r.join();
        return seen == 0 ? "old" : seen == -1 ? "new" : "torn " + Long.toHexString(seen);
    }

    static long minusOne() {
        return -1L;
    }
}
