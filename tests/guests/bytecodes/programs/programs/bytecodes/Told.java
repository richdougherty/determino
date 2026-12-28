package programs.bytecodes;

/**
 * For the assembled programs: what is on the stack, as text. An assembled method leaves its values there and calls
 * the {@code of} that takes them, so that the order and the kinds are seen.
 */
public final class Told {
    public static String of(int a) { return "" + a; }
    public static String of(int a, int b) { return a + "," + b; }
    public static String of(int a, int b, int c) { return a + "," + b + "," + c; }
    public static String of(int a, int b, int c, int d) { return a + "," + b + "," + c + "," + d; }
    public static String of(int a, int b, int c, int d, int e) { return a + "," + b + "," + c + "," + d + "," + e; }
    public static String of(int a, int b, int c, int d, int e, int f) { return a + "," + b + "," + c + "," + d + "," + e + "," + f; }
    public static String of(long a) { return "" + a; }
    public static String of(long a, long b) { return a + "," + b; }
    public static String of(long a, long b, long c) { return a + "," + b + "," + c; }
    public static String of(int a, long b, int c) { return a + "," + b + "," + c; }
    public static String of(long a, int b, long c) { return a + "," + b + "," + c; }
    public static String of(long a, int b, int c, long d) { return a + "," + b + "," + c + "," + d; }
    public static String of(int a, int b, long c, int d, int e) { return a + "," + b + "," + c + "," + d + "," + e; }
    public static String of(double a, long b, double c) { return a + "," + b + "," + c; }
    public static String of(float a) { return "" + a; }
    public static String of(double a) { return "" + a; }
    public static String of(boolean a) { return "" + a; }
    public static String of(Object a) { return "" + a; }
    public static String of(Object a, Object b) { return a + "|" + b; }
    public static String of(byte a) { return "" + a; }
    public static String of(char a) { return "" + (int) a; }
    public static String of(short a) { return "" + a; }

    /** What these give back when handed an int that their kind cannot hold: assembled code hands it over as it is. */
    public static int asInt(byte a) { return a; }
    public static int asInt(char a) { return a; }
    public static int asInt(short a) { return a; }
    public static int asInt(boolean a) { return a ? 1 : 0; }

    static int constantsMade;

    /** A bootstrap method for a constant made at first use (JVMS 5.4.3.6): each call makes another. */
    public static Object makeConstant(java.lang.invoke.MethodHandles.Lookup lookup, String name, Class<?> type) {
        return "made " + name + " #" + ++constantsMade;
    }

    /** The same for a constant that is a long: what comes back is the long itself. */
    public static long makeLong(java.lang.invoke.MethodHandles.Lookup lookup, String name, Class<?> type) {
        return 1L << 40;
    }

    public static int constantsMade() {
        return constantsMade;
    }

    private Told() {}
}
