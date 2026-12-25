package probe.cov;

/** Formatting that needs a locale's number symbols: grouping, decimals, exponents. */
public class Format {
    public static Object run() {
        return String.format("%08.3f|%,d|%e|%.2f|%10.4f|%g", 3.14159, 1234567, 12345.678, 2.005, -1.5, 0.0001234);
    }
}
