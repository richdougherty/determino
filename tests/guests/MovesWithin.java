import java.util.Arrays;

/** Copies between arrays and within one, up and down, of elements of each size, and one that ends at an element which doesn't fit. */
public class MovesWithin {
    public static void main(String[] args) {
        byte[] b = new byte[40];
        char[] c = new char[40];
        int[] i = new int[40];
        long[] l = new long[40];
        Object[] o = new Object[40];
        for (int n = 0; n < 40; n++) {
            b[n] = (byte) (n * 7);
            c[n] = (char) (n * 1111);
            i[n] = n * -77777;
            l[n] = n * 0x1234567890abL;
            o[n] = n == 30 ? 30 : "s" + n;
        }
        for (Object a : new Object[] {b, c, i, l, o}) {
            for (int[] of : new int[][] {{0, 3, 35}, {3, 0, 35}, {5, 6, 2}, {0, 1, 39}, {1, 0, 39}, {7, 7, 9}, {39, 0, 1}}) {
                System.arraycopy(a, of[0], a, of[1], of[2]);
            }
        }
        System.out.println(Arrays.hashCode(b) + " " + Arrays.hashCode(c) + " " + Arrays.hashCode(i) + " " + Arrays.hashCode(l));
        System.out.println(Arrays.toString(o));
        String[] s = new String[40];
        try {
            System.arraycopy(o, 1, s, 0, 39);
        } catch (ArrayStoreException e) {
            System.out.println(e.getMessage());
        }
        System.out.println(Arrays.toString(s));
    }
}
