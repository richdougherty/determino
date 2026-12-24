package examples.env;

/** What {@code Runtime} says of the heap. */
public final class Memory {
    private Memory() {}

    static byte[][] held;

    public static String runtime() {
        Runtime r = Runtime.getRuntime();
        held = new byte[50][100_000];
        return r.freeMemory() + " of " + r.totalMemory() + ", at most " + r.maxMemory();
    }

    /** 5 MB in one {@code new}: too much for a heap of 1 MB. */
    public static String rows() {
        try {
            held = new byte[50][100_000];
            return "made";
        } catch (OutOfMemoryError e) {
            return e.getMessage();
        }
    }
}
