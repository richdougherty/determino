package programs.bytecodes;

/**
 * double (JVMS 6.5: dadd, dsub, dmul, ddiv, drem, dneg, dcmpl, dcmpg, dconst, ldc2_w, dload, dstore, dreturn; 2.8
 * for the arithmetic). A double takes two places. Answers as Java writes a double and as its 64 bits.
 */
public final class Doubles {
    static final double NAN = Double.NaN, INF = Double.POSITIVE_INFINITY, TINY = Double.MIN_VALUE, HUGE = Double.MAX_VALUE;

    static double id(double x) { return x; }
    static double add(double a, double b) { return a + b; }
    static double sub(double a, double b) { return a - b; }
    static double mul(double a, double b) { return a * b; }
    static double div(double a, double b) { return a / b; }
    static double rem(double a, double b) { return a % b; }
    static double neg(double a) { return -a; }
    static long bits(double a) { return Double.doubleToRawLongBits(a); }

    public static String adds() {
        return add(1.5, 2.25) + "," + add(0.1, 0.2) + "," + add(HUGE, HUGE) + "," + add(INF, -INF) + "," + add(9007199254740992.0, 1.0) + "," + add(-0.0, 0.0) + "," + add(-0.0, -0.0);
    }

    public static String subtracts() {
        return sub(1.5, 2.25) + "," + sub(INF, INF) + "," + sub(0.0, 0.0) + "," + sub(-0.0, 0.0) + "," + sub(TINY, TINY) + "," + sub(-HUGE, HUGE) + "," + sub(0.3, 0.1);
    }

    public static String multiplies() {
        return mul(1.5, 2.25) + "," + mul(HUGE, 2) + "," + mul(TINY, 0.5) + "," + mul(0, INF) + "," + mul(-1, 0) + "," + mul(1e200, 1e200) + "," + mul(1.1, 1.1);
    }

    public static String divides() {
        return div(1, 3) + "," + div(1, 0) + "," + div(-1, 0) + "," + div(1, -0.0) + "," + div(0, 0) + "," + div(INF, INF) + "," + div(1, INF) + "," + div(TINY, 2);
    }

    public static String remainderIsNotIeeeRemainder() {
        return rem(5.5, 2) + "," + rem(-5.5, 2) + "," + rem(5.5, -2) + "," + rem(5, INF) + "," + rem(INF, 5) + "," + rem(5, 0) + "," + rem(-0.0, 5) + "," + rem(1e300, 3) + ","
                + rem(0.3, 0.1);
    }

    public static String negatesTheSignOnly() {
        return neg(1.5) + "," + neg(0) + "," + neg(-0.0) + "," + neg(INF) + "," + neg(NAN) + "," + bits(neg(0)) + "," + bits(neg(-0.0));
    }

    public static String theBitsOfSpecialValues() {
        return bits(0) + "," + bits(-0.0) + "," + bits(1) + "," + bits(INF) + "," + bits(-INF) + "," + bits(NAN) + "," + bits(TINY) + "," + bits(HUGE) + "," + bits(div(0, 0));
    }

    public static String roundsToNearestEven() {
        return bits(add(9007199254740992.0, 1)) + "," + bits(add(9007199254740992.0, 3)) + "," + bits(div(1, 3)) + "," + bits(mul(TINY, 0.5)) + "," + bits(mul(TINY, 1.5)) + ","
                + bits(add(0.1, 0.2)) + "," + bits(mul(2.2250738585072014E-308, 0.5));
    }

    static String lt(double a, double b) { return a < b ? "t" : "f"; }
    static String le(double a, double b) { return a <= b ? "t" : "f"; }
    static String gt(double a, double b) { return a > b ? "t" : "f"; }
    static String ge(double a, double b) { return a >= b ? "t" : "f"; }
    static String eq(double a, double b) { return a == b ? "t" : "f"; }
    static String ne(double a, double b) { return a != b ? "t" : "f"; }

    public static String compares() {
        return lt(1, 2) + lt(2, 1) + lt(1, 1) + " " + le(1, 2) + le(2, 1) + le(1, 1) + " " + gt(1, 2) + gt(2, 1) + gt(1, 1) + " " + ge(1, 2) + ge(2, 1) + ge(1, 1) + " " + eq(1, 1)
                + eq(1, 2) + " " + ne(1, 1) + ne(1, 2);
    }

    public static String nanComparesAsNothing() {
        return lt(NAN, 1) + lt(1, NAN) + le(NAN, NAN) + gt(NAN, 1) + gt(1, NAN) + ge(NAN, NAN) + eq(NAN, NAN) + ne(NAN, NAN) + ne(NAN, 1) + eq(1, NAN);
    }

    public static String noughtsAreEqualAndInfinitiesOrdered() {
        return eq(0, -0.0) + lt(-0.0, 0) + ge(-0.0, 0) + lt(-INF, INF) + gt(INF, HUGE) + lt(-INF, -HUGE) + eq(INF, INF) + lt(TINY, 0) + gt(TINY, 0);
    }

    public static String constants() {
        return id(0) + "," + id(1) + "," + id(2) + "," + id(-1) + "," + id(0.1) + "," + id(1e100) + "," + id(1e-100) + "," + id(123456789.123456789) + "," + id(HUGE) + ","
                + id(TINY) + "," + id(Math.PI);
    }

    public static String localsInEveryPlace() {
        double a = id(1), b = id(2), c = id(3), d = id(4), e = id(5);
        a = a + e;
        b = b * d;
        c = c - a;
        d = d / b;
        e = e % c;
        return a + "," + b + "," + c + "," + d + "," + e;
    }

    static double mixed(int i, double d, float f, long l, double e) { return d * 1000 + e * 100 + i * 10 + f + l; }

    public static String parametersOfOneAndTwoPlaces() {
        return "" + mixed(1, 2, 3, 4, 5) + "," + mixed(-1, 0.5, 0.25f, MAXL, -0.0);
    }

    static final long MAXL = Long.MAX_VALUE;

    public static String sumsInOrder() {
        double up = 0, down = 0;
        for (int i = 1; i <= 1000; i++) {
            up += 1.0 / i;
        }
        for (int i = 1000; i >= 1; i--) {
            down += 1.0 / i;
        }
        return bits(up) + "," + bits(down) + "," + up;
    }

    private Doubles() {}
}
