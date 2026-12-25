package probe.w32;

/**
 * As TornLong for a double field, the value stored a constant with both words not zero (1.1 is 3ff199999999999a).
 * Most 32-bit code moves a double whole; x86-32 C1 stores a constant double as two words, high first.
 */
public class TornDouble {
    static double x;
    static double seen;

    public static Object run() throws Exception {
        Thread w = new Thread(() -> x = 1.1);
        Thread r = new Thread(() -> seen = x);
        w.start();
        r.start();
        w.join();
        r.join();
        long bits = Double.doubleToRawLongBits(seen);
        return bits == 0 ? "old" : seen == 1.1 ? "new" : "torn " + Long.toHexString(bits);
    }
}
