package programs.bytecodes;

/**
 * float (JVMS 6.5: fadd, fsub, fmul, fdiv, frem, fneg, fcmpl, fcmpg, fconst, ldc, fload, fstore, freturn; 2.8 for
 * the arithmetic, which is IEEE 754's with round to nearest). Answers are given as Java writes a float and as its
 * 32 bits, so that -0.0 and the NaN that comes out are told apart.
 */
public final class Floats {
    static final float NAN = Float.NaN, INF = Float.POSITIVE_INFINITY, TINY = Float.MIN_VALUE, HUGE = Float.MAX_VALUE;

    static float id(float x) { return x; }
    static float add(float a, float b) { return a + b; }
    static float sub(float a, float b) { return a - b; }
    static float mul(float a, float b) { return a * b; }
    static float div(float a, float b) { return a / b; }
    static float rem(float a, float b) { return a % b; }
    static float neg(float a) { return -a; }
    static int bits(float a) { return Float.floatToRawIntBits(a); }

    public static String adds() {
        return add(1.5f, 2.25f) + "," + add(0.1f, 0.2f) + "," + add(HUGE, HUGE) + "," + add(INF, -INF) + "," + add(16777216f, 1f) + "," + add(-0.0f, 0.0f) + "," + add(-0.0f, -0.0f);
    }

    public static String subtracts() {
        return sub(1.5f, 2.25f) + "," + sub(INF, INF) + "," + sub(0.0f, 0.0f) + "," + sub(-0.0f, 0.0f) + "," + sub(1e-45f, 1e-45f) + "," + sub(-HUGE, HUGE);
    }

    public static String multiplies() {
        return mul(1.5f, 2.25f) + "," + mul(HUGE, 2f) + "," + mul(TINY, 0.5f) + "," + mul(0f, INF) + "," + mul(-1f, 0f) + "," + mul(1e20f, 1e20f) + "," + mul(1.1f, 1.1f);
    }

    public static String divides() {
        return div(1f, 3f) + "," + div(1f, 0f) + "," + div(-1f, 0f) + "," + div(1f, -0f) + "," + div(0f, 0f) + "," + div(INF, INF) + "," + div(1f, INF) + "," + div(TINY, 2f);
    }

    public static String remainderIsNotIeeeRemainder() {
        return rem(5.5f, 2f) + "," + rem(-5.5f, 2f) + "," + rem(5.5f, -2f) + "," + rem(5f, INF) + "," + rem(INF, 5f) + "," + rem(5f, 0f) + "," + rem(-0f, 5f) + "," + rem(1e20f, 3f);
    }

    public static String negatesTheSignOnly() {
        return neg(1.5f) + "," + neg(0f) + "," + neg(-0f) + "," + neg(INF) + "," + neg(NAN) + "," + bits(neg(0f)) + "," + bits(neg(-0f));
    }

    public static String theBitsOfSpecialValues() {
        return bits(0f) + "," + bits(-0f) + "," + bits(1f) + "," + bits(INF) + "," + bits(-INF) + "," + bits(NAN) + "," + bits(TINY) + "," + bits(HUGE) + "," + bits(div(0f, 0f));
    }

    public static String roundsToNearestEven() {
        return bits(add(16777216f, 1f)) + "," + bits(add(16777216f, 3f)) + "," + bits(add(16777218f, 1f)) + "," + bits(div(1f, 3f)) + "," + bits(mul(TINY, 0.5f)) + ","
                + bits(mul(TINY, 1.5f)) + "," + bits(mul(1.17549435e-38f, 0.5f));
    }

    static String lt(float a, float b) { return a < b ? "t" : "f"; }
    static String le(float a, float b) { return a <= b ? "t" : "f"; }
    static String gt(float a, float b) { return a > b ? "t" : "f"; }
    static String ge(float a, float b) { return a >= b ? "t" : "f"; }
    static String eq(float a, float b) { return a == b ? "t" : "f"; }
    static String ne(float a, float b) { return a != b ? "t" : "f"; }

    public static String compares() {
        return lt(1f, 2f) + lt(2f, 1f) + lt(1f, 1f) + " " + le(1f, 2f) + le(2f, 1f) + le(1f, 1f) + " " + gt(1f, 2f) + gt(2f, 1f) + gt(1f, 1f) + " " + ge(1f, 2f) + ge(2f, 1f)
                + ge(1f, 1f) + " " + eq(1f, 1f) + eq(1f, 2f) + " " + ne(1f, 1f) + ne(1f, 2f);
    }

    public static String nanComparesAsNothing() {
        // javac takes fcmpg for < and <=, fcmpl for > and >=: with a NaN every one of them is false, and != is true.
        return lt(NAN, 1f) + lt(1f, NAN) + le(NAN, NAN) + gt(NAN, 1f) + gt(1f, NAN) + ge(NAN, NAN) + eq(NAN, NAN) + ne(NAN, NAN) + ne(NAN, 1f) + eq(1f, NAN);
    }

    public static String noughtsAreEqualAndInfinitiesOrdered() {
        return eq(0f, -0f) + lt(-0f, 0f) + ge(-0f, 0f) + lt(-INF, INF) + gt(INF, HUGE) + lt(-INF, -HUGE) + eq(INF, INF) + lt(TINY, 0f) + gt(TINY, 0f);
    }

    public static String constants() {
        return id(0f) + "," + id(1f) + "," + id(2f) + "," + id(3f) + "," + id(-1f) + "," + id(0.1f) + "," + id(1e10f) + "," + id(1e-10f) + "," + id(123456.79f) + "," + id(HUGE)
                + "," + id(TINY);
    }

    public static String localsInEveryPlace() {
        float a = id(1f), b = id(2f), c = id(3f), d = id(4f), e = id(5f);
        a = a + e;
        b = b * d;
        c = c - a;
        d = d / b;
        e = e % c;
        return a + "," + b + "," + c + "," + d + "," + e;
    }

    public static String sumsInOrder() {
        float up = 0, down = 0;
        for (int i = 1; i <= 1000; i++) {
            up += 1f / i;
        }
        for (int i = 1000; i >= 1; i--) {
            down += 1f / i;
        }
        return bits(up) + "," + bits(down);
    }

    private Floats() {}
}
