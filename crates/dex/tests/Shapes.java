import java.util.function.IntBinaryOperator;

/** Each kind of instruction that `d8` makes of Java 17. Shapes.dex is this file's classes: see tests/build.sh. */
public class Shapes {
    static long total = 1L << 40;
    static boolean yes;
    static final double HALF = 0.5;
    volatile int shared;
    final String name;
    byte[] bytes = {1, -2, 3};
    short[] shorts = new short[2];

    Shapes(String name) {
        this.name = name;
    }

    synchronized int enter(int by) {
        synchronized (Shapes.class) {
            shared += by;
        }
        return shared;
    }

    static int dense(int n) {
        return switch (n) {
            case 0 -> 5;
            case 1 -> -70000;
            case 2, 3 -> 1 << 20;
            default -> n * 3;
        };
    }

    static String sparse(String s) {
        switch (s) {
            case "one":
                return "1";
            case "a thousand":
                return "1000";
            default:
                return s + '\ud800' + "\u00e9\0";
        }
    }

    double numbers(long a, int b, float f, double d, char c) {
        long l = (a / b) ^ (a << b) | ~a;
        int i = (b >>> 3) % 7 - (byte) b + (short) a;
        total += l;
        return i * d + f - (int) d + (float) a + (d > HALF ? c : -d) + (a < l ? 1 : 0);
    }

    Object arrays(Object o, int i) {
        try {
            shorts[i] = (short) (bytes[i] & 0xff);
            int[][] many = new int[3][4];
            many[1][2] = ((int[]) o).length;
            Object[] all = {o, many, int[].class};
            return all;
        } catch (ClassCastException | ArrayIndexOutOfBoundsException e) {
            return e;
        } finally {
            yes = o instanceof Runnable;
        }
    }

    int many(int a, long b, int c, double d, int e, int f) {
        IntBinaryOperator sum = (x, y) -> x + y + a;
        return f == 0 ? sum.applyAsInt(c, e) : many(a, b, c, d, e, f - 1);
    }

    record Pair(int a, String b) {
    }
}
