import java.util.function.DoubleBinaryOperator;
import java.util.function.DoubleUnaryOperator;

/** The bits of what isn't a number, from the functions of StrictMath. Java leaves them open, and processors differ. */
public class NansOfFunctions {
    static final double[] SOME = {Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, -2, 2,
        Double.longBitsToDouble(0x7ff8000000000001L), Double.longBitsToDouble(0xfff8000000000002L),
        Double.longBitsToDouble(0x7ff0000000000003L), Double.longBitsToDouble(0xfff0000000000004L)};

    static String said(double v) {
        return Double.isNaN(v) ? " " + Long.toHexString(Double.doubleToRawLongBits(v)) : " -";
    }

    static void one(String name, DoubleUnaryOperator f) {
        StringBuilder all = new StringBuilder(name);
        for (double x : SOME) all.append(said(f.applyAsDouble(x)));
        System.out.println(all);
    }

    static void two(String name, DoubleBinaryOperator f) {
        for (double x : SOME) {
            StringBuilder all = new StringBuilder(name + " " + Long.toHexString(Double.doubleToRawLongBits(x)));
            for (double y : SOME) all.append(said(f.applyAsDouble(x, y)));
            System.out.println(all);
        }
    }

    public static void main(String[] args) {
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
        two("remainder", StrictMath::IEEEremainder);
        one("Math.sin", Math::sin);
        one("Math.cos", Math::cos);
        one("Math.tan", Math::tan);
        one("Math.log", Math::log);
        one("Math.log10", Math::log10);
        one("Math.exp", Math::exp);
        two("Math.pow", Math::pow);
    }
}
