import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Random;

/** Arrays that are the same or nearly, and powers of large numbers: a real JVM has code of its own for both. */
public class Compared {
    public static void main(String[] args) {
        bytes();
        others();
        buffers();
        powers();
    }

    static void bytes() {
        int sum = 0;
        for (int length : new int[] {0, 1, 3, 4, 7, 8, 9, 12, 15, 16, 17, 31, 33}) {
            byte[] a = new byte[length], b = new byte[length];
            for (int i = 0; i < length; i++) a[i] = b[i] = (byte) (i * 7 - 90);
            StringBuilder s = new StringBuilder(length + ":" + Arrays.equals(a, b) + Arrays.mismatch(a, b));
            for (int i = 0; i < length; i++) {
                b[i] ^= (byte) 0x80;
                if (Arrays.equals(a, b)) s.append(" wrong");
                s.append(' ').append(Arrays.mismatch(a, b));
                // From anywhere, and not from the same place in both.
                for (int from = 0; from < Math.min(3, i); from++) {
                    byte[] c = new byte[length + 2];
                    System.arraycopy(b, from, c, from + 1, length - from);
                    sum = 31 * sum + Arrays.mismatch(a, from, length, c, from + 1, length + 1) + Arrays.compare(a, from, length, b, from, length);
                }
                b[i] ^= (byte) 0x80;
            }
            System.out.println(s);
        }
        System.out.println(sum);
        System.out.println(Arrays.equals((byte[]) null, null) + " " + Arrays.equals(new byte[1], null) + " " + Arrays.equals(new byte[9], new byte[8])
            + " " + Arrays.mismatch(new byte[9], new byte[8]));
    }

    static void others() {
        char[] c = "a text of some chars".toCharArray(), d = c.clone();
        short[] s = new short[11], t = s.clone();
        int[] i = {1, 2, 3, 4, 5}, j = i.clone();
        long[] l = {1, Long.MIN_VALUE, 3}, k = l.clone();
        double[] x = {0.0, Double.NaN, 1}, y = {0.0, Double.longBitsToDouble(0x7ff8000000000001L), 1};
        System.out.println(Arrays.equals(c, d) + " " + Arrays.mismatch(s, t) + " " + Arrays.mismatch(i, j) + " " + Arrays.equals(l, k)
            + " " + Arrays.mismatch(x, y));
        for (int at = 0; at < 20; at += 3) {
            d[at] = 'X';
            System.out.print(Arrays.equals(c, d) + " " + Arrays.mismatch(c, d) + " ");
            d[at] = c[at];
        }
        s[10] = 1;
        j[4] = 6;
        k[1] = 0;
        y[0] = -0.0;
        System.out.println(Arrays.mismatch(s, t) + " " + Arrays.mismatch(i, j) + " " + Arrays.mismatch(l, k) + " " + Arrays.mismatch(x, y)
            + " " + Arrays.equals(new char[0], new char[0]));
        try {
            Arrays.mismatch(c, null);
        } catch (NullPointerException e) {
            System.out.println("null");
        }
    }

    static void buffers() {
        ByteBuffer a = ByteBuffer.allocateDirect(40), b = ByteBuffer.allocateDirect(41);
        for (int i = 0; i < 40; i++) {
            a.put(i, (byte) i);
            b.put(i + 1, (byte) i);
        }
        b.position(1);
        System.out.print(a.mismatch(b) + " " + a.equals(b));
        for (int i = 0; i < 40; i += 13) {
            b.put(i + 1, (byte) -1);
            System.out.print(" " + a.mismatch(b));
            b.put(i + 1, (byte) i);
        }
        System.out.println(" " + a.compareTo(b));
    }

    static void powers() {
        Random random = new Random(5);
        for (int bits : new int[] {32, 63, 64, 65, 96, 128, 256, 521, 1024}) {
            BigInteger mod = new BigInteger(bits, random).setBit(0).setBit(bits - 1);
            BigInteger base = new BigInteger(bits + 9, random), power = new BigInteger(Math.min(bits, 70), random);
            System.out.println(bits + " " + base.modPow(power, mod).hashCode() + " " + base.modPow(power, mod.shiftLeft(1)).hashCode()
                + " " + mod.subtract(BigInteger.ONE).modPow(BigInteger.TWO, mod));
        }
        // All digits as large as can be.
        BigInteger most = BigInteger.ONE.shiftLeft(256).subtract(BigInteger.ONE);
        System.out.println(most.subtract(BigInteger.TWO).modPow(most, most) + " " + BigInteger.TWO.modPow(BigInteger.valueOf(256), most));
    }
}
