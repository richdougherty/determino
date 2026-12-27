package programs.bytecodes;

/**
 * int as Java has it (JVMS 6.5: iadd, isub, imul, idiv, irem, ineg, ishl, ishr, iushr, iand, ior, ixor, iinc, i2b,
 * i2c, i2s, iconst, bipush, sipush, the if and if_icmp families). Each method gives its answer as text, the same on
 * any JVM. Operands go through a call, so that javac leaves the arithmetic to the machine.
 */
public final class Ints {
    static final int MIN = Integer.MIN_VALUE, MAX = Integer.MAX_VALUE;

    static int id(int x) { return x; }
    static int add(int a, int b) { return a + b; }
    static int sub(int a, int b) { return a - b; }
    static int mul(int a, int b) { return a * b; }
    static int div(int a, int b) { return a / b; }
    static int rem(int a, int b) { return a % b; }
    static int neg(int a) { return -a; }
    static int shl(int a, int b) { return a << b; }
    static int shr(int a, int b) { return a >> b; }
    static int ushr(int a, int b) { return a >>> b; }
    static int and(int a, int b) { return a & b; }
    static int or(int a, int b) { return a | b; }
    static int xor(int a, int b) { return a ^ b; }

    public static String addsAndWraps() {
        return add(2, 3) + "," + add(MAX, 1) + "," + add(MIN, -1) + "," + add(MAX, MAX) + "," + add(MIN, MIN);
    }

    public static String subtractsAndWraps() {
        return sub(2, 3) + "," + sub(MIN, 1) + "," + sub(MAX, -1) + "," + sub(0, MIN) + "," + sub(-1, MAX);
    }

    public static String multipliesAndWraps() {
        return mul(6, 7) + "," + mul(65536, 65536) + "," + mul(46341, 46341) + "," + mul(MIN, -1) + "," + mul(MAX, MAX) + "," + mul(-3, 5);
    }

    public static String negates() {
        return neg(5) + "," + neg(-5) + "," + neg(0) + "," + neg(MIN) + "," + neg(MAX);
    }

    public static String dividesTowardsNought() {
        return div(7, 2) + "," + div(-7, 2) + "," + div(7, -2) + "," + div(-7, -2) + "," + div(0, 5) + "," + div(MAX, MIN) + "," + div(MIN, MAX);
    }

    public static String theSmallestDividedByMinusOne() {
        return div(MIN, -1) + "," + rem(MIN, -1) + "," + div(MIN, 1) + "," + rem(MIN, 1);
    }

    public static String remainderHasTheSignOfTheDividend() {
        return rem(7, 2) + "," + rem(-7, 2) + "," + rem(7, -2) + "," + rem(-7, -2) + "," + rem(5, 7) + "," + rem(-5, 7) + "," + rem(MIN, MAX);
    }

    public static String dividesByNought() {
        String out = "";
        try {
            out += div(1, 0);
        } catch (ArithmeticException e) {
            out += "div threw";
        }
        try {
            out += rem(1, 0);
        } catch (ArithmeticException e) {
            out += ", rem threw";
        }
        try {
            out += div(0, 0);
        } catch (ArithmeticException e) {
            out += ", 0/0 threw";
        }
        return out;
    }

    public static String divisionByNoughtSaysSo() {
        try {
            return "" + div(MIN, 0);
        } catch (ArithmeticException e) {
            return e.getMessage();
        }
    }

    public static String shiftsLeftByTheLowFiveBits() {
        return shl(1, 0) + "," + shl(1, 31) + "," + shl(1, 32) + "," + shl(1, 33) + "," + shl(1, -1) + "," + shl(-1, 31) + "," + shl(3, 31) + "," + shl(MAX, 1);
    }

    public static String shiftsRightWithTheSign() {
        return shr(-8, 1) + "," + shr(-8, 33) + "," + shr(-8, 32) + "," + shr(MIN, 31) + "," + shr(MAX, 31) + "," + shr(-1, 100) + "," + shr(8, -31);
    }

    public static String shiftsRightWithoutTheSign() {
        return ushr(-8, 1) + "," + ushr(-8, 32) + "," + ushr(-1, 31) + "," + ushr(MIN, 31) + "," + ushr(-1, 33) + "," + ushr(8, 2) + "," + ushr(-1, -1);
    }

    public static String andOrXor() {
        return and(0xF0F0, 0xFF00) + "," + or(0xF0F0, 0xFF00) + "," + xor(0xF0F0, 0xFF00) + "," + and(-1, MIN) + "," + or(MIN, MAX) + "," + xor(-1, MAX) + "," + xor(MIN, MIN);
    }

    static int toByte(int x) { return (byte) x; }
    static int toChar(int x) { return (char) x; }
    static int toShort(int x) { return (short) x; }

    public static String narrowsToByte() {
        return toByte(127) + "," + toByte(128) + "," + toByte(200) + "," + toByte(-129) + "," + toByte(256) + "," + toByte(MIN) + "," + toByte(MAX) + "," + toByte(-1);
    }

    public static String narrowsToChar() {
        return toChar(65) + "," + toChar(-1) + "," + toChar(65536 + 65) + "," + toChar(MIN) + "," + toChar(MAX) + "," + toChar(-65536);
    }

    public static String narrowsToShort() {
        return toShort(32767) + "," + toShort(32768) + "," + toShort(40000) + "," + toShort(-32769) + "," + toShort(65536) + "," + toShort(MIN) + "," + toShort(MAX);
    }

    public static String incrementsALocal() {
        int a = id(5), b = id(MAX), c = id(MIN), d = id(0), e = id(0);
        a++;
        b++;
        c--;
        d += 127;
        e += -128;
        return a + "," + b + "," + c + "," + d + "," + e;
    }

    public static String incrementsALocalByMoreThanAByte() {
        int a = id(5), b = id(5), c = id(MAX);
        a += 1000;
        b += -32768;
        c += 32767;
        return a + "," + b + "," + c;
    }

    public static String smallConstants() {
        return id(-1) + "," + id(0) + "," + id(1) + "," + id(2) + "," + id(3) + "," + id(4) + "," + id(5);
    }

    public static String byteShortAndPoolConstants() {
        return id(6) + "," + id(-2) + "," + id(127) + "," + id(-128) + "," + id(128) + "," + id(-129) + "," + id(32767) + "," + id(-32768) + "," + id(32768) + "," + id(-32769)
                + "," + id(MAX) + "," + id(MIN);
    }

    static String eq(int a, int b) { return a == b ? "t" : "f"; }
    static String ne(int a, int b) { return a != b ? "t" : "f"; }
    static String lt(int a, int b) { return a < b ? "t" : "f"; }
    static String ge(int a, int b) { return a >= b ? "t" : "f"; }
    static String gt(int a, int b) { return a > b ? "t" : "f"; }
    static String le(int a, int b) { return a <= b ? "t" : "f"; }

    public static String comparesTwo() {
        return eq(1, 1) + eq(1, 2) + " " + ne(1, 1) + ne(1, 2) + " " + lt(1, 2) + lt(2, 1) + lt(1, 1) + " " + ge(1, 2) + ge(2, 1) + ge(1, 1) + " " + gt(1, 2) + gt(2, 1) + gt(1, 1)
                + " " + le(1, 2) + le(2, 1) + le(1, 1);
    }

    public static String comparesAcrossTheSign() {
        return lt(MIN, MAX) + lt(MAX, MIN) + gt(-1, 0) + le(MIN, MIN) + ge(MAX, MAX) + lt(-1, 1) + gt(MIN, -1) + eq(MIN, MAX) + ne(MIN, MAX);
    }

    static String eq0(int a) { return a == 0 ? "t" : "f"; }
    static String ne0(int a) { return a != 0 ? "t" : "f"; }
    static String lt0(int a) { return a < 0 ? "t" : "f"; }
    static String ge0(int a) { return a >= 0 ? "t" : "f"; }
    static String gt0(int a) { return a > 0 ? "t" : "f"; }
    static String le0(int a) { return a <= 0 ? "t" : "f"; }

    public static String comparesWithNought() {
        return eq0(0) + eq0(1) + " " + ne0(0) + ne0(-1) + " " + lt0(-1) + lt0(0) + lt0(1) + " " + ge0(-1) + ge0(0) + ge0(1) + " " + gt0(-1) + gt0(0) + gt0(1) + " " + le0(-1) + le0(0)
                + le0(1) + " " + lt0(MIN) + gt0(MAX);
    }

    static boolean not(boolean b) { return !b; }
    static boolean both(boolean a, boolean b) { return a & b; }
    static boolean either(boolean a, boolean b) { return a | b; }
    static boolean differ(boolean a, boolean b) { return a ^ b; }

    public static String truthsAreInts() {
        return not(true) + "," + not(false) + "," + both(true, false) + "," + either(true, false) + "," + differ(true, true) + "," + differ(true, false);
    }

    public static String loopsAndSums() {
        int sum = 0;
        for (int i = id(1); i <= 100; i++) {
            sum += i;
        }
        int product = 1;
        for (int i = 0; i < 40; i++) {
            product *= 3;
        }
        return sum + "," + product;
    }

    private Ints() {}
}
