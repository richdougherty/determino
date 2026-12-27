/** The bits of what isn't a number, after each kind of arithmetic. Java leaves them open. */
public class Nans {
    static float f(int bits) { return Float.intBitsToFloat(bits); }
    static double d(long bits) { return Double.longBitsToDouble(bits); }
    static void say(String what, float v) { System.out.println(what + " " + Integer.toHexString(Float.floatToRawIntBits(v))); }
    static void say(String what, double v) { System.out.println(what + " " + Long.toHexString(Double.doubleToRawLongBits(v))); }
    static void floats(String what, float a, float b) {
        say(what + " f+", a + b); say(what + " f-", a - b); say(what + " f*", a * b); say(what + " f/", a / b); say(what + " f%", a % b);
        say(what + " f2d", (double) a); say(what + " fneg", -a);
    }
    static void doubles(String what, double a, double b) {
        say(what + " d+", a + b); say(what + " d-", a - b); say(what + " d*", a * b); say(what + " d/", a / b); say(what + " d%", a % b);
        say(what + " d2f", (float) a); say(what + " sqrt", Math.sqrt(a)); say(what + " strict", StrictMath.sqrt(a));
    }
    public static void main(String[] args) {
        float inf = Float.POSITIVE_INFINITY; double dinf = Double.POSITIVE_INFINITY;
        floats("zeros", 0f, 0f); floats("infs", inf, inf); floats("inf-inf", inf, -inf); floats("0inf", 0f, inf); floats("infzero", inf, 0f);
        int[] some = {0x7fc00001, 0xffc00002, 0x7f800003, 0xff800004};
        for (int a : some) { floats(Integer.toHexString(a) + ",1", f(a), 1f); floats("1," + Integer.toHexString(a), 1f, f(a));
            for (int b : some) floats(Integer.toHexString(a) + "," + Integer.toHexString(b), f(a), f(b)); }
        doubles("zeros", 0d, 0d); doubles("infs", dinf, dinf); doubles("inf-inf", dinf, -dinf); doubles("0inf", 0d, dinf); doubles("infzero", dinf, 0d); doubles("neg", -1d, 0d);
        long[] many = {0x7ff8000000000001L, 0xfff8000000000002L, 0x7ff0000000000003L, 0xfff0000000000004L};
        for (long a : many) { doubles(Long.toHexString(a) + ",1", d(a), 1d); doubles("1," + Long.toHexString(a), 1d, d(a));
            for (long b : many) doubles(Long.toHexString(a) + "," + Long.toHexString(b), d(a), d(b)); }
    }
}
