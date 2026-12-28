import java.util.*;
import java.util.function.DoubleBinaryOperator;

/** What StrictMath gives, to the last bit, as a sum over many numbers for each method. In 17 they are native. */
public class StrictSums {
    static final double[] EDGES = {0.0, -0.0, 1, -1, 0.5, -0.5, 1.5, 2, 3, 6, 10, 22, 1e15, 1e22, 1e300, 1e-300, 710, -710, 709.8, 710.4,
        -745.2, 5e-324, -5e-324, 2.2e-308, 0x1p-28, 0x1p-29, 0x1p-54, 0x1p66, 0x1p1000, 6381956970095103.0 * 0x1p797, Math.PI,
        Math.PI / 2, -Math.PI / 2, Math.PI / 4, 3 * Math.PI / 4, Double.MAX_VALUE, Double.POSITIVE_INFINITY,
        Double.NEGATIVE_INFINITY, Double.NaN};

    static double number(SplittableRandom r, int kind) {
        return switch (kind) {
            case 0 -> r.nextDouble() * 2 - 1;
            case 1 -> Double.longBitsToDouble(r.nextLong());
            case 2 -> (r.nextDouble() - 0.5) * 1500;
            case 3 -> Math.nextAfter(r.nextInt(200_000) * (Math.PI / 2), r.nextBoolean() ? 1e9 : -1e9);
            default -> 1 + (r.nextDouble() - 0.5) * Math.scalb(1.0, -r.nextInt(40));
        };
    }

    public static void main(String[] args) {
        Map<String, DoubleBinaryOperator> all = new LinkedHashMap<>();
        all.put("sin", (x, y) -> StrictMath.sin(x));
        all.put("cos", (x, y) -> StrictMath.cos(x));
        all.put("tan", (x, y) -> StrictMath.tan(x));
        all.put("asin", (x, y) -> StrictMath.asin(x));
        all.put("acos", (x, y) -> StrictMath.acos(x));
        all.put("atan", (x, y) -> StrictMath.atan(x));
        all.put("atan2", StrictMath::atan2);
        all.put("sinh", (x, y) -> StrictMath.sinh(x));
        all.put("cosh", (x, y) -> StrictMath.cosh(x));
        all.put("tanh", (x, y) -> StrictMath.tanh(x));
        all.put("log", (x, y) -> StrictMath.log(x));
        all.put("log10", (x, y) -> StrictMath.log10(x));
        all.put("log1p", (x, y) -> StrictMath.log1p(x));
        all.put("expm1", (x, y) -> StrictMath.expm1(x));
        all.put("sqrt", (x, y) -> StrictMath.sqrt(x));
        all.put("IEEEremainder", StrictMath::IEEEremainder);
        all.forEach((name, f) -> {
            long sum = 0;
            for (double x : EDGES) {
                for (double y : EDGES) {
                    sum = sum * 31 + Double.doubleToLongBits(f.applyAsDouble(x, y));
                }
            }
            SplittableRandom r = new SplittableRandom(7);
            for (int i = 0; i < 1000; i++) {
                double x = number(r, i % 5), y = i % 2 == 0 ? number(r, i % 5) : Math.scalb(x, r.nextInt(130) - 65);
                sum = sum * 31 + Double.doubleToLongBits(f.applyAsDouble(x, y));
            }
            System.out.println(name + " " + Long.toHexString(sum));
        });
    }
}
