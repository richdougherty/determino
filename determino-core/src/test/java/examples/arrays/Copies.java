package examples.arrays;

import java.util.Arrays;

/** Single-threaded arraycopy semantics: overlaps, partial copies on a bad element, exceptions. */
public class Copies {
    public static void main(String[] args) {
        int[] a = {0, 1, 2, 3, 4, 5};
        System.arraycopy(a, 0, a, 2, 4);
        System.out.println(Arrays.toString(a));
        int[] b = {0, 1, 2, 3, 4, 5};
        System.arraycopy(b, 2, b, 0, 4);
        System.out.println(Arrays.toString(b));
        Object[] src = {"x", "y", 3, "z"};
        String[] dst = new String[4];
        try {
            System.arraycopy(src, 0, dst, 0, 4);
        } catch (ArrayStoreException e) {
            System.out.println("ASE " + Arrays.toString(dst));
        }
        for (Object[] bad : new Object[][] {{null, 0, a, 0, 1}, {a, 0, new long[6], 0, 1}, {a, -1, a, 0, 1},
                {a, 0, a, 0, 7}, {a, 0, a, 3, 4}, {a, 0, a, 0, -1}, {"s", 0, a, 0, 1}}) {
            try {
                System.arraycopy(bad[0], (Integer) bad[1], bad[2], (Integer) bad[3], (Integer) bad[4]);
                System.out.println("no exception");
            } catch (RuntimeException e) {
                System.out.println(e.getClass().getSimpleName() + " " + Arrays.toString(a));
            }
        }
        boolean[] z = {true, false};
        boolean[] z2 = new boolean[2];
        System.arraycopy(z, 0, z2, 0, 2);
        System.out.println(Arrays.toString(z2));
    }
}
