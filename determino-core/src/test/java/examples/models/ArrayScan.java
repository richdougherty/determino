package examples.models;

/**
 * One thread scanning and filling a large array, as a compressor does: a weak model has nothing to choose here, so
 * its cost should grow with the array's length, not its square.
 */
public final class ArrayScan {
    private ArrayScan() {}

    public static String scan1k() {
        return scan(1024);
    }

    public static String scan2k() {
        return scan(2048);
    }

    public static String scan4k() {
        return scan(4096);
    }

    /** Writes then sums {@code n} bytes. */
    static String scan(int n) {
        byte[] b = new byte[n];
        for (int i = 0; i < n; i++) {
            b[i] = (byte) i;
        }
        long sum = 0;
        for (int i = 0; i < n; i++) {
            sum += b[i];
        }
        return String.valueOf(sum);
    }
}
