package probe.w32;

/**
 * As TornDouble for an element of a double[].
 */
public class TornDoubleElement {
    static final double[] A = new double[1];
    static double seen;

    public static Object run() throws Exception {
        Thread w = new Thread(() -> A[0] = 1.1);
        Thread r = new Thread(() -> seen = A[0]);
        w.start();
        r.start();
        w.join();
        r.join();
        long bits = Double.doubleToRawLongBits(seen);
        return bits == 0 ? "old" : seen == 1.1 ? "new" : "torn " + Long.toHexString(bits);
    }
}
