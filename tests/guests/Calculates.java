import java.util.Arrays;
import java.util.Objects;

/** What only calculates, of numbers that are special and of others: a line for each method. With `functions` what Math gives by the machine's own functions, with `same` one comparison. */
class Calculates {
    static final int[] INTS = {0, 1, -1, 2, 7, 31, 32, 48, 57, 58, 65, 97, 170, 223, 247, 255, 256, 65535, 0x12345678, -0x12345678,
        46341, 1 << 30, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE + 1};
    static final long[] LONGS = {0, 1, -1, 3, 63, 64, 1L << 31, 1L << 32, -(1L << 32), 3037000500L, 0x123456789abcdefL, -0x123456789abcdefL,
        Long.MAX_VALUE, Long.MIN_VALUE, Long.MIN_VALUE + 1};
    static final double[] DOUBLES = {0.0, -0.0, 1, -1, 0.5, -0.5, 1.5, -1.5, 2.5, -2.5, 0.49999999999999994, 1e-300, -1e-300, 1e300, 3.7, -3.7,
        4503599627370497.5, 9007199254740993.0, 1e19, -1e19, Double.MIN_VALUE, -Double.MIN_VALUE, Double.MAX_VALUE,
        Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NaN};
    static final float[] FLOATS = {0f, -0f, 1f, -1f, 0.5f, -0.5f, 1.5f, -2.5f, 0.49999997f, 1e-30f, 1e30f, 3.7f, -3.7f, 8388609f, 3e9f, -3e9f,
        Float.MIN_VALUE, -Float.MIN_VALUE, Float.MAX_VALUE, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NaN};

    interface OfInt { long of(int a); }
    interface OfInts { long of(int a, int b); }
    interface OfLong { long of(long a); }
    interface OfLongs { long of(long a, long b); }
    interface OfDouble { double of(double a); }
    interface OfDoubles { double of(double a, double b); }
    interface OfFloat { float of(float a); }
    interface OfFloats { float of(float a, float b); }

    static long sum;
    static int thrown;

    static void add(long v) {
        sum = sum * 1000003 + v;
    }

    static void add(double v) {
        add(v != v ? 77 : Double.doubleToRawLongBits(v));
    }

    static void say(String name) {
        System.out.println(name + " " + Long.toHexString(sum) + (thrown > 0 ? " and threw " + thrown : ""));
        sum = 0;
        thrown = 0;
    }

    static void threw(RuntimeException e) {
        thrown++;
        add(Objects.hash(e.getClass().getName(), e.getMessage()));
        for (StackTraceElement at : e.getStackTrace()) {
            if (at.getMethodName().equals("ints") || at.getMethodName().equals("longs")) {
                break;
            }
            if (!at.getClassName().startsWith("Calculates")) {
                add(at.getMethodName().hashCode());
            }
        }
    }

    static void ints(String name, OfInt f) {
        for (int a : INTS) {
            try {
                add(f.of(a));
            } catch (ArithmeticException e) {
                threw(e);
            }
        }
        say(name);
    }

    static void ints(String name, OfInts f) {
        for (int a : INTS) {
            for (int b : INTS) {
                try {
                    add(f.of(a, b));
                } catch (ArithmeticException | IndexOutOfBoundsException e) {
                    threw(e);
                }
            }
        }
        say(name);
    }

    static void longs(String name, OfLong f) {
        for (long a : LONGS) {
            try {
                add(f.of(a));
            } catch (ArithmeticException e) {
                threw(e);
            }
        }
        say(name);
    }

    static void longs(String name, OfLongs f) {
        for (long a : LONGS) {
            for (long b : LONGS) {
                try {
                    add(f.of(a, b));
                } catch (ArithmeticException | IndexOutOfBoundsException e) {
                    threw(e);
                }
            }
        }
        say(name);
    }

    static void doubles(String name, OfDouble f) {
        for (double a : DOUBLES) {
            add(f.of(a));
        }
        say(name);
    }

    static void doubles(String name, OfDoubles f) {
        for (double a : DOUBLES) {
            for (double b : DOUBLES) {
                add(f.of(a, b));
            }
        }
        say(name);
    }

    static void floats(String name, OfFloat f) {
        for (float a : FLOATS) {
            add(f.of(a));
        }
        say(name);
    }

    static void floats(String name, OfFloats f) {
        for (float a : FLOATS) {
            for (float b : FLOATS) {
                add(f.of(a, b));
            }
        }
        say(name);
    }

    public static void main(String[] args) {
        if (args.length > 0 && args[0].equals("same")) {
            String a = "abcdefghijklmnopqrstuvwxyz", b = new String(a.getBytes());
            System.out.println(same(a, b));
            return;
        }
        if (args.length > 0) {
            doubles("sin", Math::sin);
            doubles("cos", Math::cos);
            doubles("tan", Math::tan);
            doubles("tanh", Math::tanh);
            doubles("log", Math::log);
            doubles("log10", Math::log10);
            doubles("exp", Math::exp);
            doubles("cbrt", Math::cbrt);
            doubles("pow", Math::pow);
            many();
            return;
        }
        ints("abs", (int a) -> Math.abs(a));
        longs("abs long", (long a) -> Math.abs(a));
        doubles("abs double", (double a) -> Math.abs(a));
        floats("abs float", (float a) -> Math.abs(a));
        ints("max", (a, b) -> Math.max(a, b));
        ints("min", (a, b) -> Math.min(a, b));
        longs("max long", (a, b) -> Math.max(a, b));
        longs("min long", (a, b) -> Math.min(a, b));
        doubles("max double", (a, b) -> Math.max(a, b));
        doubles("min double", (a, b) -> Math.min(a, b));
        floats("max float", (a, b) -> Math.max(a, b));
        floats("min float", (a, b) -> Math.min(a, b));
        ints("add", (a, b) -> Math.addExact(a, b));
        ints("subtract", (a, b) -> Math.subtractExact(a, b));
        ints("multiply", (a, b) -> Math.multiplyExact(a, b));
        ints("increment", (int a) -> Math.incrementExact(a));
        ints("decrement", (int a) -> Math.decrementExact(a));
        ints("negate", (int a) -> Math.negateExact(a));
        longs("add long", (a, b) -> Math.addExact(a, b));
        longs("subtract long", (a, b) -> Math.subtractExact(a, b));
        longs("multiply long", (a, b) -> Math.multiplyExact(a, b));
        longs("increment long", (long a) -> Math.incrementExact(a));
        longs("decrement long", (long a) -> Math.decrementExact(a));
        longs("negate long", (long a) -> Math.negateExact(a));
        longs("high", Math::multiplyHigh);
        longs("unsigned high", Math::unsignedMultiplyHigh);
        doubles("sqrt", Math::sqrt);
        ints("strict max", (a, b) -> StrictMath.max(a, b));
        ints("strict min", (a, b) -> StrictMath.min(a, b));
        floats("strict max float", (a, b) -> StrictMath.max(a, b));
        floats("strict min float", (a, b) -> StrictMath.min(a, b));
        doubles("strict max double", (a, b) -> StrictMath.max(a, b));
        doubles("strict min double", (a, b) -> StrictMath.min(a, b));
        doubles("strict sqrt", StrictMath::sqrt);
        doubles("floor", Math::floor);
        doubles("ceil", Math::ceil);
        doubles("rint", Math::rint);
        doubles("round", (double a) -> Math.round(a));
        floats("round float", (float a) -> Math.round(a));
        for (double c : new double[] {0.0, -0.0, 1, -1e300, 1e-310, Double.NaN, Double.POSITIVE_INFINITY}) {
            doubles("fma " + c, (a, b) -> Math.fma(a, b, c));
            floats("fma float " + (float) c, (a, b) -> Math.fma(a, b, (float) c));
        }
        doubles("signum", (double a) -> Math.signum(a));
        floats("signum float", (float a) -> Math.signum(a));
        // Of what isn't a number the sign is open.
        doubles("copy sign", (a, b) -> b != b ? 0 : Math.copySign(a, b));
        floats("copy sign float", (a, b) -> b != b ? 0 : Math.copySign(a, b));
        for (double a : DOUBLES) {
            add(Double.doubleToLongBits(a));
            add(Double.isFinite(a) ? 1 : 0);
            add(Double.isInfinite(a) ? 1 : 0);
        }
        for (float a : FLOATS) {
            add(Float.floatToIntBits(a));
            add(Float.isFinite(a) ? 1 : 0);
            add(Float.isInfinite(a) ? 1 : 0);
        }
        say("bits of doubles and floats");
        ints("bit count", (int a) -> Integer.bitCount(a));
        ints("leading", (int a) -> Integer.numberOfLeadingZeros(a));
        ints("trailing", (int a) -> Integer.numberOfTrailingZeros(a));
        ints("reverse", (int a) -> Integer.reverse(a));
        ints("reverse bytes", (int a) -> Integer.reverseBytes(a));
        ints("reverse chars", (int a) -> Character.reverseBytes((char) a));
        ints("reverse shorts", (int a) -> Short.reverseBytes((short) a));
        ints("compress", (a, b) -> Integer.compress(a, b));
        ints("expand", (a, b) -> Integer.expand(a, b));
        ints("compare", (a, b) -> Integer.compareUnsigned(a, b));
        ints("divide", (a, b) -> Integer.divideUnsigned(a, b));
        ints("remainder", (a, b) -> Integer.remainderUnsigned(a, b));
        longs("bit count long", (long a) -> Long.bitCount(a));
        longs("leading long", (long a) -> Long.numberOfLeadingZeros(a));
        longs("trailing long", (long a) -> Long.numberOfTrailingZeros(a));
        longs("reverse long", (long a) -> Long.reverse(a));
        longs("reverse bytes long", (long a) -> Long.reverseBytes(a));
        longs("compress long", (a, b) -> Long.compress(a, b));
        longs("expand long", (a, b) -> Long.expand(a, b));
        longs("compare long", (a, b) -> Long.compareUnsigned(a, b));
        longs("divide long", (a, b) -> Long.divideUnsigned(a, b));
        longs("remainder long", (a, b) -> Long.remainderUnsigned(a, b));
        for (char c = 0; c < 400; c++) {
            add((Character.isDigit(c) ? 1 : 0) + (Character.isLowerCase(c) ? 2 : 0) + (Character.isUpperCase(c) ? 4 : 0)
                + (Character.isWhitespace(c) ? 8 : 0));
        }
        say("characters");
        ints("index", (a, b) -> Objects.checkIndex(a, b));
        longs("index long", (a, b) -> Objects.checkIndex(a, b));
        strings();
        for (float a : FLOATS) {
            if (a == a) {
                add(Float.floatToFloat16(a));
                add(Float.float16ToFloat((short) Float.floatToRawIntBits(a)));
                add(Float.float16ToFloat((short) (Float.floatToRawIntBits(a) >> 16)));
            }
        }
        say("halves");
        searches();
    }

    /** Numbers of all sizes, and next to each other, to the functions that go through many ways. */
    static void many() {
        long seed = 42;
        for (int i = 0; i < 4000; i++) {
            seed = seed * 6364136223846793005L + 1442695040888963407L;
            double any = Double.longBitsToDouble(seed), small = (seed >> 40) / 65536.0, near = 1 + (seed >> 44) * 0x1p-40;
            add(Math.exp(any));
            add(Math.exp(small));
            add(Math.cbrt(any));
            add(Math.pow(Math.abs(any), small / 64));
            add(Math.pow(near, small * 1e6));
            add(Math.pow(near, small * 1e13));
            add(Math.pow(small, i % 40 - 20));
            add(Math.pow(2, small * 9));
        }
        say("many");
        for (int i = 0; i < 65536; i++) {
            float v = Float.float16ToFloat((short) i);
            add(Float.floatToRawIntBits(v));
            add(Float.floatToFloat16(v));
            add(Float.floatToFloat16(Float.intBitsToFloat(i << 16 | (i * 31 & 0xffff))));
        }
        say("all halves");
    }

    /** Texts in others, of one byte for each character and of two. */
    static void searches() {
        String[] all = {"", "a", "b", "ab", "aab", "aabaabaac", "aac", "c", "\u20ac", "a\u20ac", "\u20aca", "aab\u20acaab\u20acaac", "b\u20aca",
            "aac\u20ac", "\u20acaac", "aab\u20acaac\u0101", "\ud83d\ude00", "x\ud83d\ude00aac", "\uac61", "\u6161a"};
        for (String a : all) {
            for (String b : all) {
                add(a.indexOf(b));
                add(a.indexOf(b, 1));
                add(a.indexOf(b, 4));
                add(a.compareTo(b));
                add(b.compareTo(a));
                add(new StringBuilder(a).append('\u20ac').indexOf(b, 2));
                add(a.contains(b) ? 1 : 0);
            }
            for (int c : new int[] {'a', 'c', 0xe9, 0x20ac, 0x101, 0x1f600, 0x61, 0xac61}) {
                add(a.indexOf(c));
                add(a.indexOf(c, 3));
            }
        }
        say("searches");
    }

    static boolean same(String a, String b) {
        return a.equals(b);
    }

    static void strings() {
        String[] all = {"", "a", "b", "ab", "abcdefgh", "abcdefgi", "abcdefghi", "abcdefghijklmnopqrstuvwxyz", "abcdefghijklmnopqrstuvwxy\u00e9",
            "\u00e9", "\u20ac", "a\u20ac", "abcdefgh\u20ac", "abcdefgh\u20ad", "abcdefgh\u20ac\u0101", "\ud83d\ude00"};
        for (String a : all) {
            for (String b : all) {
                String other = new StringBuilder(b).toString();
                add((a.equals(other) ? 1 : 0) + (a.equals(b) ? 2 : 0));
                add(a.compareTo(other));
            }
            add(a.equals(null) ? 1 : 0);
            add(a.equals((Object) 1) ? 1 : 0);
            StringBuilder s = new StringBuilder(a).append('\u20ac').append('x').reverse();
            s.setCharAt(0, 'y');
            add(s.toString().hashCode());
            for (int i = 0; i < a.length(); i++) {
                add(a.charAt(i));
            }
            for (int i : new int[] {-1, a.length()}) {
                try {
                    add(a.charAt(i));
                } catch (StringIndexOutOfBoundsException e) {
                    threw(e);
                }
            }
        }
        String[] sorted = all.clone();
        Arrays.sort(sorted);
        add(Arrays.hashCode(sorted));
        say("strings");
    }
}
