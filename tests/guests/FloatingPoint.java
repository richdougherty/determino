import java.util.function.DoubleBinaryOperator;
import java.util.function.DoubleUnaryOperator;

/** One number for each operation on floats and doubles, made of its results for many operands, the awkward ones among them. */
public class FloatingPoint {
    static final int MANY = 1500;
    static long state;

    static long next() {
        state ^= state << 13;
        state ^= state >>> 7;
        state ^= state << 17;
        return state;
    }

    /** Any bits at all, or a number of moderate size, or one next to a power of two, or a subnormal one. */
    static double operand() {
        long bits = next();
        return switch ((int) (bits >>> 60) & 3) {
            case 0 -> Double.longBitsToDouble(bits);
            case 1 -> (bits >> 20) / 4294967296.0;
            case 2 -> Double.longBitsToDouble((1023 + (bits >> 58)) << 52 | (bits & 3) - 1 & 0xfffffffffffffL);
            default -> Double.longBitsToDouble(bits & 0x800fffffffffffffL);
        };
    }

    static long with(long all, double v) {
        return all * 31 + Double.doubleToLongBits(v);
    }

    static void one(String name, DoubleUnaryOperator f) {
        state = 88172645463325252L;
        long all = 0;
        for (int i = 0; i < MANY; i++) all = with(all, f.applyAsDouble(operand()));
        System.out.println(name + " " + Long.toHexString(all));
    }

    static void two(String name, DoubleBinaryOperator f) {
        state = 88172645463325252L;
        long all = 0;
        for (int i = 0; i < MANY; i++) all = with(all, f.applyAsDouble(operand(), operand()));
        System.out.println(name + " " + Long.toHexString(all));
    }

    /** A product and nearly its opposite: what is left is what one rounding, and not two, makes of it. */
    static double left(double x, double y) {
        return Math.fma(x, y, -(x * y));
    }

    static float left(float x, float y) {
        return Math.fma(x, y, -(x * y));
    }

    public static void main(String[] args) {
        two("add", (x, y) -> x + y);
        two("subtract", (x, y) -> x - y);
        two("multiply", (x, y) -> x * y);
        two("divide", (x, y) -> x / y);
        two("remainder", (x, y) -> x % y);
        two("fma", (x, y) -> Math.fma(x, y, x));
        two("fma, what is left", (x, y) -> left(x, y));
        two("float add", (x, y) -> (float) x + (float) y);
        two("float multiply", (x, y) -> (float) x * (float) y);
        two("float divide", (x, y) -> (float) x / (float) y);
        two("float remainder", (x, y) -> (float) x % (float) y);
        two("float fma", (x, y) -> Math.fma((float) x, (float) y, (float) x));
        two("float fma, what is left", (x, y) -> left((float) x, (float) y));
        one("to int and long", x -> (int) x + (double) (long) x + (int) (float) x);
        one("from long", x -> (double) Double.doubleToLongBits(x) + (float) Double.doubleToLongBits(x));
        one("sqrt", Math::sqrt);
        one("rint", Math::rint);
        one("floor", Math::floor);
        one("sin", StrictMath::sin);
        one("cos", StrictMath::cos);
        one("tan", StrictMath::tan);
        one("asin", StrictMath::asin);
        one("acos", StrictMath::acos);
        one("atan", StrictMath::atan);
        one("sinh", StrictMath::sinh);
        one("cosh", StrictMath::cosh);
        one("tanh", StrictMath::tanh);
        one("log", StrictMath::log);
        one("log10", StrictMath::log10);
        one("log1p", StrictMath::log1p);
        one("exp", StrictMath::exp);
        one("expm1", StrictMath::expm1);
        one("cbrt", StrictMath::cbrt);
        two("pow", StrictMath::pow);
        two("atan2", StrictMath::atan2);
        two("hypot", StrictMath::hypot);
    }
}
