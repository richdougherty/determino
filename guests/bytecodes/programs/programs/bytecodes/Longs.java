package programs.bytecodes;

/**
 * long (JVMS 6.5: ladd, lsub, lmul, ldiv, lrem, lneg, lshl, lshr, lushr, land, lor, lxor, lcmp, lconst, ldc2_w,
 * lload, lstore, lreturn). A long takes two places among the locals and on the stack.
 */
public final class Longs {
    static final long MIN = Long.MIN_VALUE, MAX = Long.MAX_VALUE;

    static long id(long x) { return x; }
    static long add(long a, long b) { return a + b; }
    static long sub(long a, long b) { return a - b; }
    static long mul(long a, long b) { return a * b; }
    static long div(long a, long b) { return a / b; }
    static long rem(long a, long b) { return a % b; }
    static long neg(long a) { return -a; }
    static long shl(long a, int b) { return a << b; }
    static long shr(long a, int b) { return a >> b; }
    static long ushr(long a, int b) { return a >>> b; }
    static long and(long a, long b) { return a & b; }
    static long or(long a, long b) { return a | b; }
    static long xor(long a, long b) { return a ^ b; }

    public static String addsAndWraps() {
        return add(2, 3) + "," + add(MAX, 1) + "," + add(MIN, -1) + "," + add(MAX, MAX) + "," + add(1L << 32, 1L << 32) + "," + add(Integer.MAX_VALUE, 1);
    }

    public static String subtractsAndWraps() {
        return sub(2, 3) + "," + sub(MIN, 1) + "," + sub(MAX, -1) + "," + sub(0, MIN) + "," + sub(Integer.MIN_VALUE, 1);
    }

    public static String multipliesAndWraps() {
        return mul(6, 7) + "," + mul(1L << 32, 1L << 32) + "," + mul(3037000500L, 3037000500L) + "," + mul(MIN, -1) + "," + mul(MAX, MAX) + "," + mul(65536, 65536);
    }

    public static String negates() {
        return neg(5) + "," + neg(-5) + "," + neg(0) + "," + neg(MIN) + "," + neg(MAX);
    }

    public static String dividesTowardsNought() {
        return div(7, 2) + "," + div(-7, 2) + "," + div(7, -2) + "," + div(-7, -2) + "," + div(MAX, MIN) + "," + div(MIN, MAX) + "," + div(MIN, -1) + "," + rem(MIN, -1);
    }

    public static String remainderHasTheSignOfTheDividend() {
        return rem(7, 2) + "," + rem(-7, 2) + "," + rem(7, -2) + "," + rem(-7, -2) + "," + rem(5, 7) + "," + rem(MIN, MAX) + "," + rem(MAX, 1L << 40);
    }

    public static String dividesByNought() {
        String out = "";
        try {
            out += div(1, 0);
        } catch (ArithmeticException e) {
            out += "div threw";
        }
        try {
            out += rem(MIN, 0);
        } catch (ArithmeticException e) {
            out += ", rem threw";
        }
        return out;
    }

    public static String shiftsLeftByTheLowSixBits() {
        return shl(1, 0) + "," + shl(1, 31) + "," + shl(1, 32) + "," + shl(1, 63) + "," + shl(1, 64) + "," + shl(1, 65) + "," + shl(1, -1) + "," + shl(-1, 63) + "," + shl(MAX, 1);
    }

    public static String shiftsRightWithTheSign() {
        return shr(-8, 1) + "," + shr(-8, 65) + "," + shr(-8, 64) + "," + shr(MIN, 63) + "," + shr(MAX, 63) + "," + shr(-1, 100) + "," + shr(MIN, 32);
    }

    public static String shiftsRightWithoutTheSign() {
        return ushr(-8, 1) + "," + ushr(-8, 64) + "," + ushr(-1, 63) + "," + ushr(MIN, 63) + "," + ushr(-1, 65) + "," + ushr(-1, 32) + "," + ushr(-1, -1);
    }

    public static String andOrXor() {
        return and(0xF0F0F0F0F0L, 0xFF00FF00FFL) + "," + or(0xF0F0F0F0F0L, 0xFF00FF00FFL) + "," + xor(0xF0F0F0F0F0L, 0xFF00FF00FFL) + "," + and(-1, MIN) + "," + or(MIN, MAX)
                + "," + xor(-1, MAX);
    }

    static String lt(long a, long b) { return a < b ? "t" : "f"; }
    static String ge(long a, long b) { return a >= b ? "t" : "f"; }
    static String gt(long a, long b) { return a > b ? "t" : "f"; }
    static String le(long a, long b) { return a <= b ? "t" : "f"; }
    static String eq(long a, long b) { return a == b ? "t" : "f"; }
    static String ne(long a, long b) { return a != b ? "t" : "f"; }

    public static String compares() {
        return lt(1, 2) + lt(2, 1) + lt(1, 1) + " " + ge(1, 2) + ge(2, 1) + ge(1, 1) + " " + gt(1, 2) + gt(2, 1) + gt(1, 1) + " " + le(1, 2) + le(2, 1) + le(1, 1) + " " + eq(1, 1)
                + eq(1, 2) + " " + ne(1, 1) + ne(1, 2);
    }

    public static String comparesWhatAnIntCannotTell() {
        // The two differ only above the low 32 bits, or only by more than an int holds.
        return lt(1L << 32, 1L << 33) + gt(1L << 32, 0) + eq(1L << 32, 0) + lt(MIN, MAX) + gt(MIN, MAX) + lt(MAX, MIN) + eq(4294967297L, 1) + ne(MIN, 0) + le(MIN, MIN);
    }

    public static String constants() {
        return id(0) + "," + id(1) + "," + id(2) + "," + id(-1) + "," + id(4294967296L) + "," + id(MAX) + "," + id(MIN) + "," + id(0x7FFFFFFFL) + "," + id(0x80000000L);
    }

    public static String localsInEveryPlace() {
        // Locals 0 to 9: lload_0..3 and lstore_0..3, and those with an index.
        long a = id(1), b = id(2), c = id(3), d = id(4), e = id(5);
        a = a + e;
        b = b * d;
        c = c - a;
        d = d + b;
        e = e + c;
        return a + "," + b + "," + c + "," + d + "," + e;
    }

    static long mixed(int i, long l, int j, long m) { return l * 1000 + m * 100 + i * 10 + j; }

    public static String parametersOfOneAndTwoPlaces() {
        return "" + mixed(1, 2, 3, 4) + "," + mixed(-1, MAX, 0, 0);
    }

    public static String loopsAndSums() {
        long sum = 0, product = 1;
        for (long i = id(1); i <= 100000; i += 7) {
            sum += i * i;
        }
        for (int i = 0; i < 70; i++) {
            product *= 3;
        }
        return sum + "," + product;
    }

    private Longs() {}
}
