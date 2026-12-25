package probe.w32;

/**
* As TornLong with a volatile field: never torn. One thread writes a long, another reads it. On a 32-bit JVM a plain long is two words, and the reader can get one
 * word of the old value and one of the new: a value nobody wrote (JLS 17.7).
 */
public class TornVolatile {
    static volatile long x;
    static long seen;

    public static Object run() throws Exception {
        Thread w = new Thread(() -> x = -1L);
        Thread r = new Thread(() -> seen = x);
        w.start();
        r.start();
        w.join();
        r.join();
        return seen == 0 ? "old" : seen == -1 ? "new" : "torn " + Long.toHexString(seen);
    }
}
