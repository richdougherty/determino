package probe.grid;

/**
 * Every arithmetic, shift, comparison and conversion instruction against the values at the edges of each type. One line
 * for each cell; no threads. The values come from arrays, so the compiler of the class file folds nothing.
 */
public class Numbers {
    static final int[] INTS = {0, 1, -1, 2, -2, 7, -7, 31, 32, 33, 63, 64, 65, 255, 256, 65535, 65536, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MAX_VALUE - 1, Integer.MIN_VALUE + 1, 0x55555555, 0xAAAAAAAA};
    static final long[] LONGS = {0, 1, -1, 2, -7, 31, 32, 63, 64, 65, 1L << 31, (1L << 31) - 1, -(1L << 31), 1L << 32, (1L << 32) + 1, Long.MAX_VALUE, Long.MIN_VALUE, Long.MAX_VALUE - 1, Long.MIN_VALUE + 1, 0x5555555555555555L, 0xAAAAAAAAAAAAAAAAL, 1L << 53, (1L << 53) + 1};
    static final float[] FLOATS = {0f, -0f, 1f, -1f, 0.5f, 1.5f, -1.5f, 2.5f, 3.5f, Float.MIN_VALUE, -Float.MIN_VALUE, Float.MIN_NORMAL, Float.MAX_VALUE, -Float.MAX_VALUE, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NaN, 2147483647f, 2147483648f, -2147483649f, 9.223372e18f, 1e10f, 16777216f, 16777217f, 0.1f};
    static final double[] DOUBLES = {0d, -0d, 1d, -1d, 0.5d, 1.5d, -1.5d, 2.5d, 3.5d, Double.MIN_VALUE, -Double.MIN_VALUE, Double.MIN_NORMAL, Double.MAX_VALUE, -Double.MAX_VALUE, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NaN, 2147483647d, 2147483648d, -2147483649d, 9.223372036854775807e18, -9.3e18, 1e300, 9007199254740993d, 0.1d, 3.4028235e38, 3.5e38, 1e-46};

    static StringBuilder log;

    static void say(String op, Object a, Object b, Object r) {
        log.append(op).append(' ').append(a).append(' ').append(b).append(" = ").append(r).append('\n');
    }

    static String bits(float f) {
        return Float.isNaN(f) ? "NaN" : f + "/" + Integer.toHexString(Float.floatToRawIntBits(f));
    }

    static String bits(double d) {
        return Double.isNaN(d) ? "NaN" : d + "/" + Long.toHexString(Double.doubleToRawLongBits(d));
    }

    static void ints() {
        for (int a : INTS) {
            say("ineg", a, "", -a);
            say("i2b", a, "", (byte) a);
            say("i2c", a, "", (int) (char) a);
            say("i2s", a, "", (short) a);
            say("i2l", a, "", (long) a);
            say("i2f", a, "", bits((float) a));
            say("i2d", a, "", bits((double) a));
            say("iinc", a, "", inc(a));
            say("ifeq..", a, "", (a == 0 ? "eq" : "ne") + (a < 0 ? " lt" : " ge") + (a > 0 ? " gt" : " le"));
            for (int b : INTS) {
                say("iadd", a, b, a + b);
                say("isub", a, b, a - b);
                say("imul", a, b, a * b);
                try {
                    say("idiv", a, b, a / b);
                } catch (ArithmeticException e) {
                    say("idiv", a, b, e.getMessage());
                }
                try {
                    say("irem", a, b, a % b);
                } catch (ArithmeticException e) {
                    say("irem", a, b, e.getMessage());
                }
                say("ishl", a, b, a << b);
                say("ishr", a, b, a >> b);
                say("iushr", a, b, a >>> b);
                say("iand", a, b, a & b);
                say("ior", a, b, a | b);
                say("ixor", a, b, a ^ b);
                say("if_icmp", a, b, (a == b ? "eq" : "ne") + (a < b ? " lt" : " ge") + (a > b ? " gt" : " le"));
            }
        }
    }

    static int inc(int a) {
        a += 127;
        a -= 128;
        a += 1000; // wide
        return a;
    }

    static void longs() {
        for (long a : LONGS) {
            say("lneg", a, "", -a);
            say("l2i", a, "", (int) a);
            say("l2f", a, "", bits((float) a));
            say("l2d", a, "", bits((double) a));
            for (long b : LONGS) {
                say("ladd", a, b, a + b);
                say("lsub", a, b, a - b);
                say("lmul", a, b, a * b);
                try {
                    say("ldiv", a, b, a / b);
                } catch (ArithmeticException e) {
                    say("ldiv", a, b, e.getMessage());
                }
                try {
                    say("lrem", a, b, a % b);
                } catch (ArithmeticException e) {
                    say("lrem", a, b, e.getMessage());
                }
                say("land", a, b, a & b);
                say("lor", a, b, a | b);
                say("lxor", a, b, a ^ b);
                say("lcmp", a, b, (a == b ? "eq" : "ne") + (a < b ? " lt" : " ge") + (a > b ? " gt" : " le"));
            }
            for (int b : INTS) {
                say("lshl", a, b, a << b);
                say("lshr", a, b, a >> b);
                say("lushr", a, b, a >>> b);
            }
        }
    }

    static void floats() {
        for (float a : FLOATS) {
            say("fneg", bits(a), "", bits(-a));
            say("f2i", bits(a), "", (int) a);
            say("f2l", bits(a), "", (long) a);
            say("f2d", bits(a), "", bits((double) a));
            for (float b : FLOATS) {
                say("fadd", bits(a), bits(b), bits(a + b));
                say("fsub", bits(a), bits(b), bits(a - b));
                say("fmul", bits(a), bits(b), bits(a * b));
                say("fdiv", bits(a), bits(b), bits(a / b));
                say("frem", bits(a), bits(b), bits(a % b));
                say("fcmp", bits(a), bits(b), (a == b ? "eq" : "ne") + (a < b ? " lt" : " !lt") + (a > b ? " gt" : " !gt") + (a <= b ? " le" : " !le") + (a >= b ? " ge" : " !ge") + (a != b ? " ne" : " !ne"));
            }
        }
    }

    static void doubles() {
        for (double a : DOUBLES) {
            say("dneg", bits(a), "", bits(-a));
            say("d2i", bits(a), "", (int) a);
            say("d2l", bits(a), "", (long) a);
            say("d2f", bits(a), "", bits((float) a));
            for (double b : DOUBLES) {
                say("dadd", bits(a), bits(b), bits(a + b));
                say("dsub", bits(a), bits(b), bits(a - b));
                say("dmul", bits(a), bits(b), bits(a * b));
                say("ddiv", bits(a), bits(b), bits(a / b));
                say("drem", bits(a), bits(b), bits(a % b));
                say("dcmp", bits(a), bits(b), (a == b ? "eq" : "ne") + (a < b ? " lt" : " !lt") + (a > b ? " gt" : " !gt") + (a <= b ? " le" : " !le") + (a >= b ? " ge" : " !ge") + (a != b ? " ne" : " !ne"));
            }
        }
    }

    /** What the libraries make of the same values through intrinsics a machine might write itself. */
    static void library() {
        for (int a : INTS) {
            say("Integer.bitCount", a, "", Integer.bitCount(a) + " " + Integer.numberOfLeadingZeros(a) + " " + Integer.numberOfTrailingZeros(a) + " " + Integer.reverse(a) + " " + Integer.reverseBytes(a) + " " + Integer.highestOneBit(a));
            say("Math.abs", a, "", Math.abs(a) + " " + Integer.signum(a) + " " + Integer.toString(a, 16) + " " + Integer.toUnsignedString(a) + " " + Integer.hashCode(a));
            for (int b : INTS) {
                say("Math.min/max", a, b, Math.min(a, b) + " " + Math.max(a, b) + " " + Integer.compare(a, b) + " " + Integer.compareUnsigned(a, b) + " " + Integer.rotateLeft(a, b) + " " + Integer.rotateRight(a, b) + " " + Math.floorMod(a, b == 0 ? 1 : b) + " " + Math.floorDiv(a, b == 0 ? 1 : b) + " " + Math.multiplyHigh(a, b));
                try {
                    say("Math.addExact", a, b, Math.addExact(a, b));
                } catch (ArithmeticException e) {
                    say("Math.addExact", a, b, e.getMessage());
                }
                try {
                    say("Math.multiplyExact", a, b, Math.multiplyExact(a, b));
                } catch (ArithmeticException e) {
                    say("Math.multiplyExact", a, b, e.getMessage());
                }
            }
        }
        for (long a : LONGS) {
            say("Long.bitCount", a, "", Long.bitCount(a) + " " + Long.numberOfLeadingZeros(a) + " " + Long.numberOfTrailingZeros(a) + " " + Long.reverse(a) + " " + Long.reverseBytes(a) + " " + Long.hashCode(a) + " " + Long.toUnsignedString(a));
            for (long b : LONGS) {
                say("Math.multiplyHigh", a, b, Math.multiplyHigh(a, b) + " " + Math.unsignedMultiplyHigh(a, b) + " " + Long.compareUnsigned(a, b) + " " + (b == 0 ? "" : Long.divideUnsigned(a, b) + " " + Long.remainderUnsigned(a, b)));
            }
        }
        for (double a : DOUBLES) {
            say("Math.sqrt", bits(a), "", bits(Math.sqrt(a)) + " " + bits(Math.abs(a)) + " " + bits(Math.floor(a)) + " " + bits(Math.ceil(a)) + " " + bits(Math.rint(a)) + " " + Math.round(a) + " " + bits(Math.signum(a)) + " " + Double.hashCode(a) + " " + Long.toHexString(Double.doubleToLongBits(a)) + " " + Math.getExponent(a) + " " + bits(Math.ulp(a)));
            for (double b : DOUBLES) {
                say("Math.min/max", bits(a), bits(b), bits(Math.min(a, b)) + " " + bits(Math.max(a, b)) + " " + Double.compare(a, b) + " " + bits(Math.copySign(a, b)) + " " + bits(Math.fma(a, b, 1.0)) + " " + bits(Math.IEEEremainder(a, b)));
            }
        }
        for (float a : FLOATS) {
            say("Math.round", bits(a), "", Math.round(a) + " " + bits(Math.abs(a)) + " " + Float.hashCode(a) + " " + Integer.toHexString(Float.floatToIntBits(a)) + " " + bits((float) Math.sqrt(a)) + " " + Float.toString(a) + " " + Float.compare(a, 0f));
        }
    }

    public static Object run(String part) {
        log = new StringBuilder();
        switch (part) {
            case "ints" -> ints();
            case "longs" -> longs();
            case "floats" -> floats();
            case "doubles" -> doubles();
            default -> library();
        }
        return log.toString();
    }
}
