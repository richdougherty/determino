package programs.bytecodes;

/**
 * Going elsewhere in a method (JVMS 6.5: goto, if_acmpeq, if_acmpne, ifnull, ifnonnull; the int comparisons are in
 * {@link Ints}; goto_w, jsr and ret are in the assembled programs).
 */
public final class Jumps {
    static final class Thing {}

    static String same(Object a, Object b) { return a == b ? "t" : "f"; }
    static String other(Object a, Object b) { return a != b ? "t" : "f"; }
    static String isNull(Object a) { return a == null ? "t" : "f"; }
    static String isNotNull(Object a) { return a != null ? "t" : "f"; }

    public static String comparesReferences() {
        Thing a = new Thing(), b = new Thing();
        Thing[] array = new Thing[1];
        return same(a, a) + same(a, b) + same(a, null) + same(null, null) + same(array, array) + same(array, a) + " " + other(a, a) + other(a, b) + other(null, b) + other(null, null);
    }

    public static String comparesWithNull() {
        Thing a = new Thing();
        return isNull(a) + isNull(null) + isNull(new int[0]) + " " + isNotNull(a) + isNotNull(null);
    }

    public static String loopsOfEveryShape() {
        int whiles = 0, dos = 0, fors = 0, i = 0;
        while (i < 5) {
            whiles += i++;
        }
        do {
            dos += i--;
        } while (i > 0);
        outer:
        for (int a = 0; a < 5; a++) {
            for (int b = 0; b < 5; b++) {
                if (b == 3) {
                    continue outer;
                }
                if (a == 3) {
                    break outer;
                }
                fors += a * 10 + b;
            }
        }
        return whiles + "," + dos + "," + fors;
    }

    static String sign(int x) { return x < 0 ? "minus" : x == 0 ? "nought" : "plus"; }

    public static String conditionsInConditions() {
        return sign(-5) + "," + sign(0) + "," + sign(5);
    }

    static boolean shortCircuit(int a, int b) { return a > 0 && b / a > 1 || a == 0; }

    public static String andOrStopEarly() {
        return shortCircuit(0, 1) + "," + shortCircuit(1, 5) + "," + shortCircuit(1, 1) + "," + shortCircuit(-1, 9);
    }

    static int collatz(long n) {
        int steps = 0;
        while (n != 1) {
            n = n % 2 == 0 ? n / 2 : 3 * n + 1;
            steps++;
        }
        return steps;
    }

    public static String aLongLoop() {
        return collatz(27) + "," + collatz(97) + "," + collatz(1);
    }

    private Jumps() {}
}
