import java.util.Arrays;
import jdk.incubator.vector.ByteVector;
import jdk.incubator.vector.DoubleVector;
import jdk.incubator.vector.FloatVector;
import jdk.incubator.vector.IntVector;
import jdk.incubator.vector.LongVector;
import jdk.incubator.vector.ShortVector;
import jdk.incubator.vector.VectorMask;
import jdk.incubator.vector.VectorOperators;
import jdk.incubator.vector.VectorShuffle;

/** Uses the Vector API, with vectors of a fixed size and with the processor's widest. */
class Vectors {
    static int sum(int[] x, int[] y) {
        var s = IntVector.SPECIES_PREFERRED;
        int sum = 0, i = 0;
        for (; i < s.loopBound(x.length); i += s.length()) {
            var v = IntVector.fromArray(s, x, i);
            var w = IntVector.fromArray(s, y, i);
            var less = v.compare(VectorOperators.LT, w);
            sum += v.mul(w).add(3, less).reduceLanes(VectorOperators.ADD);
            v.blend(w, less).lanewise(VectorOperators.LSHL, 2).intoArray(x, i);
        }
        for (; i < x.length; i++) {
            sum += x[i] * y[i] + (x[i] < y[i] ? 3 : 0);
            x[i] = Math.max(x[i], y[i]) << 2;
        }
        return sum;
    }

    static float dot(float[] f, float[] g) {
        var s = FloatVector.SPECIES_128;
        var all = FloatVector.zero(s);
        for (int i = 0; i < f.length; i += 4) {
            all = FloatVector.fromArray(s, f, i).fma(FloatVector.fromArray(s, g, i), all);
        }
        return all.reduceLanes(VectorOperators.ADD);
    }

    public static void main(String[] args) {
        if (args.length > 0) {
            System.out.println(ByteVector.SPECIES_PREFERRED.vectorBitSize() + " " + LongVector.SPECIES_PREFERRED.length());
        }
        int[] x = new int[37], y = new int[37];
        float[] f = new float[16], g = new float[16];
        Arrays.setAll(x, i -> i * 7 - 50);
        Arrays.setAll(y, i -> 100 - 3 * i);
        for (int i = 0; i < 16; i++) {
            f[i] = i / 3f;
            g[i] = 1f / (i + 1);
        }
        System.out.println(sum(x, y) + " " + Arrays.toString(x));
        System.out.println(dot(f, g));

        var b = ByteVector.SPECIES_128;
        var text = ByteVector.fromArray(b, "say \"hello\" to it".getBytes(), 0);
        var quotes = text.compare(VectorOperators.EQ, (byte) '"');
        System.out.println(Long.toBinaryString(quotes.toLong()) + " " + quotes.firstTrue() + " " + quotes.trueCount());
        System.out.println(text.rearrange(VectorShuffle.iota(b, 1, 1, true)));
        System.out.println(text.compress(quotes.not()));
        System.out.println(text.convertShape(VectorOperators.B2S, ShortVector.SPECIES_256, 0).lanewise(VectorOperators.MUL, 300));

        var d = DoubleVector.SPECIES_256;
        var two = DoubleVector.broadcast(d, 2).withLane(1, -9);
        System.out.println(two.lanewise(VectorOperators.SQRT) + " " + two.abs().div(4) + " " + two.lanewise(VectorOperators.SIN));
        long[] some = {1, 2, 3, 4, 5};
        var tail = VectorMask.fromArray(LongVector.SPECIES_256, new boolean[] {true, false, false, true}, 0);
        LongVector.broadcast(LongVector.SPECIES_256, 9).intoArray(some, 1, tail);
        System.out.println(Arrays.toString(some) + " " + LongVector.fromArray(LongVector.SPECIES_128, some, 0, new int[] {4, 0}, 0));
        try {
            IntVector.fromArray(IntVector.SPECIES_128, x, 34);
        } catch (IndexOutOfBoundsException e) {
            System.out.println(e.getMessage());
        }
    }
}
