package probe.w32;

/**
 * As TornLongComputed for an element of a long[]: one thread writes it, another reads it. HotSpot's x86-32
 * interpreter moves a long field whole and a long[] element as two words.
 */
public class TornElement {
    static final long[] A = new long[1];
    static long seen;

    public static Object run() throws Exception {
        Thread w = new Thread(() -> A[0] = minusOne());
        Thread r = new Thread(() -> seen = A[0]);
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
