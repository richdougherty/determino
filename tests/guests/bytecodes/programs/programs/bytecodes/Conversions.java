package programs.bytecodes;

/**
 * From one kind of number to another (JVMS 6.5: i2l, i2f, i2d, l2i, l2f, l2d, f2i, f2l, f2d, d2i, d2l, d2f). To a
 * whole number: a NaN is nought, and what doesn't fit is the largest or the smallest. To a float or double: the
 * nearest, ties to even.
 */
public final class Conversions {
    static long i2l(int x) { return x; }
    static float i2f(int x) { return x; }
    static double i2d(int x) { return x; }
    static int l2i(long x) { return (int) x; }
    static float l2f(long x) { return x; }
    static double l2d(long x) { return x; }
    static int f2i(float x) { return (int) x; }
    static long f2l(float x) { return (long) x; }
    static double f2d(float x) { return x; }
    static int d2i(double x) { return (int) x; }
    static long d2l(double x) { return (long) x; }
    static float d2f(double x) { return (float) x; }

    public static String intToLongKeepsTheSign() {
        return i2l(0) + "," + i2l(-1) + "," + i2l(Integer.MAX_VALUE) + "," + i2l(Integer.MIN_VALUE);
    }

    public static String longToIntKeepsTheLowBits() {
        return l2i(0) + "," + l2i(-1) + "," + l2i(4294967296L) + "," + l2i(4294967297L) + "," + l2i(2147483648L) + "," + l2i(Long.MAX_VALUE) + "," + l2i(Long.MIN_VALUE) + ","
                + l2i(-2147483649L);
    }

    public static String intToFloatRounds() {
        return i2f(0) + "," + i2f(-1) + "," + i2f(16777216) + "," + i2f(16777217) + "," + i2f(16777219) + "," + i2f(Integer.MAX_VALUE) + "," + i2f(Integer.MIN_VALUE) + ","
                + Float.floatToRawIntBits(i2f(33554433));
    }

    public static String intToDoubleIsExact() {
        return i2d(0) + "," + i2d(-1) + "," + i2d(16777217) + "," + i2d(Integer.MAX_VALUE) + "," + i2d(Integer.MIN_VALUE);
    }

    public static String longToFloatRounds() {
        return l2f(0) + "," + l2f(-1) + "," + l2f(16777217L) + "," + l2f(Long.MAX_VALUE) + "," + l2f(Long.MIN_VALUE) + "," + l2f(1L << 40) + "," + l2f((1L << 40) + 1) + ","
                + Float.floatToRawIntBits(l2f(0x7FFFFFC000000001L));
    }

    public static String longToDoubleRounds() {
        return l2d(0) + "," + l2d(-1) + "," + l2d(9007199254740993L) + "," + l2d(Long.MAX_VALUE) + "," + l2d(Long.MIN_VALUE) + "," + l2d(9007199254740995L) + ","
                + Double.doubleToRawLongBits(l2d(0x7FFFFFFFFFFFFC01L));
    }

    public static String floatToIntTowardsNought() {
        return f2i(1.9f) + "," + f2i(-1.9f) + "," + f2i(0.5f) + "," + f2i(-0.5f) + "," + f2i(-0f) + "," + f2i(2147483520f) + "," + f2i(16777216f);
    }

    public static String floatToIntOfWhatDoesNotFit() {
        return f2i(Float.NaN) + "," + f2i(Float.POSITIVE_INFINITY) + "," + f2i(Float.NEGATIVE_INFINITY) + "," + f2i(2147483648f) + "," + f2i(-2147483904f) + "," + f2i(1e30f)
                + "," + f2i(-1e30f) + "," + f2i(Float.MIN_VALUE);
    }

    public static String floatToLong() {
        return f2l(1.9f) + "," + f2l(-1.9f) + "," + f2l(Float.NaN) + "," + f2l(Float.POSITIVE_INFINITY) + "," + f2l(Float.NEGATIVE_INFINITY) + "," + f2l(9.223372e18f) + ","
                + f2l(9.223373e18f) + "," + f2l(-1e30f) + "," + f2l(4294967296f);
    }

    public static String floatToDoubleIsExact() {
        return f2d(0.1f) + "," + f2d(-0f) + "," + f2d(Float.NaN) + "," + f2d(Float.POSITIVE_INFINITY) + "," + f2d(Float.MIN_VALUE) + "," + f2d(Float.MAX_VALUE) + ","
                + Double.doubleToRawLongBits(f2d(-0f));
    }

    public static String doubleToIntTowardsNought() {
        return d2i(1.9) + "," + d2i(-1.9) + "," + d2i(0.5) + "," + d2i(-0.0) + "," + d2i(2147483647.9) + "," + d2i(-2147483648.9) + "," + d2i(1e9);
    }

    public static String doubleToIntOfWhatDoesNotFit() {
        return d2i(Double.NaN) + "," + d2i(Double.POSITIVE_INFINITY) + "," + d2i(Double.NEGATIVE_INFINITY) + "," + d2i(2147483648.0) + "," + d2i(-2147483649.0) + "," + d2i(1e300)
                + "," + d2i(-1e300) + "," + d2i(4294967297.0);
    }

    public static String doubleToLong() {
        return d2l(1.9) + "," + d2l(-1.9) + "," + d2l(Double.NaN) + "," + d2l(Double.POSITIVE_INFINITY) + "," + d2l(Double.NEGATIVE_INFINITY) + "," + d2l(9.223372036854775E18)
                + "," + d2l(9.223372036854776E18) + "," + d2l(-1e300) + "," + d2l(4294967297.5);
    }

    public static String doubleToFloatRounds() {
        return d2f(0.1) + "," + d2f(1e40) + "," + d2f(-1e40) + "," + d2f(1e-50) + "," + d2f(-1e-50) + "," + d2f(Double.NaN) + "," + d2f(16777217.0) + "," + d2f(3.4028235677973366E38)
                + "," + d2f(3.4028235E38) + "," + Float.floatToRawIntBits(d2f(-1e-50)) + "," + Float.floatToRawIntBits(d2f(1e-45)) + "," + Float.floatToRawIntBits(d2f(7e-46));
    }

    static int viaChar(double x) { return (char) x; }
    static int viaByte(long x) { return (byte) x; }
    static int viaShort(float x) { return (short) x; }

    public static String narrowsInTwoSteps() {
        // To a byte, short or char from anything wider goes by way of an int (JLS 5.1.3): d2i then i2c, and so on.
        return viaChar(65.7) + "," + viaChar(-1.0) + "," + viaChar(1e10) + "," + viaByte(511L) + "," + viaByte(Long.MIN_VALUE) + "," + viaShort(40000f) + "," + viaShort(1e10f)
                + "," + viaShort(Float.NaN);
    }

    private Conversions() {}
}
