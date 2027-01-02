import java.util.Random;

/** The last bit of hypot, for numbers of like size, of all sizes and next to nothing. */
public class Hypotenuses {
    public static void main(String[] args) {
        Random random = new Random(17);
        for (int kind = 0; kind < 6; kind++) {
            long sum = 0;
            for (int i = 0; i < 2000; i++) {
                double a = Double.longBitsToDouble(random.nextLong()), b = Double.longBitsToDouble(random.nextLong());
                switch (kind) {
                    case 0: a = random.nextDouble(); b = random.nextDouble(); break;
                    case 1: a = random.nextDouble() * 1e6; b = random.nextDouble(); break;
                    case 2: b = Math.scalb(a, random.nextInt(8) - 4) * random.nextDouble(); break;
                    case 3: a = Double.longBitsToDouble(random.nextLong() >>> 10); b = Double.longBitsToDouble(random.nextLong() >>> 11); break;
                    case 4: a = Double.longBitsToDouble(random.nextLong() >>> 12); b = Double.longBitsToDouble(random.nextLong() >>> random.nextInt(50) + 12); break;
                    default:
                }
                sum = sum * 31 + Double.doubleToLongBits(Math.hypot(a, b));
                sum = sum * 31 + Double.doubleToLongBits(StrictMath.hypot(b, a));
            }
            System.out.println(kind + " " + Long.toHexString(sum));
        }
        double nan = Double.NaN, large = Double.MAX_VALUE, least = Double.MIN_VALUE;
        double[][] some = {{nan, Double.NEGATIVE_INFINITY}, {nan, 1}, {-0.0, -0.0}, {-3, 4}, {large, large}, {least, least}, {3 * least, 4 * least}, {1e200, 1e-200}};
        for (double[] each : some) {
            System.out.println(each[0] + " " + each[1] + " " + Math.hypot(each[0], each[1]));
        }
    }
}
