import java.lang.reflect.Array;
import java.util.Arrays;

/** Copies of all kinds of arrays, of many lengths, also within one array; and one that a thread makes while another looks. */
public class Copying {
    static final int[] FROM = {1, 1, 1, 1, 1, 1, 1, 1, 1, 1}, TO = new int[10];

    static void fill(Object a, int n) {
        for (int i = 0; i < n; i++) {
            Class<?> of = a.getClass().getComponentType();
            if (of == boolean.class) Array.setBoolean(a, i, i % 3 == 0);
            else if (of == byte.class) Array.setByte(a, i, (byte) (i - 100));
            else if (of == char.class) Array.setChar(a, i, (char) (65 + i));
            else if (of == short.class) Array.setShort(a, i, (short) (i * -7));
            else if (of == String.class) Array.set(a, i, "s" + i);
            else Array.set(a, i, of == int.class ? (Object) (i * 3) : of == long.class ? (Object) (i * 5L << 33)
                : of == float.class ? (Object) (i / 2f) : (Object) (i / 4.0));
        }
    }

    static int hash(Object a, int n) {
        int h = 1;
        for (int i = 0; i < n; i++) h = 31 * h + Array.get(a, i).hashCode();
        return h;
    }

    public static void main(String[] args) throws Exception {
        Thread t = new Thread(() -> System.arraycopy(FROM, 0, TO, 0, 10), "copier");
        t.start();
        t.join();
        System.out.println(Arrays.toString(TO));
        final int n = 80;
        for (Class<?> of : new Class<?>[] {boolean.class, byte.class, char.class, short.class, int.class, long.class, float.class, double.class, String.class}) {
            int all = 0;
            for (int length : new int[] {0, 1, 3, 4, 5, 8, 9, 31, 32, 33, 47, 64, 67}) {
                for (int[] at : new int[][] {{0, 0}, {0, 1}, {1, 0}, {5, 12}, {12, 5}, {2, 13}}) {
                    Object a = Array.newInstance(of, n), b = Array.newInstance(of, n);
                    fill(a, n);
                    fill(b, 7);
                    if (of == String.class) Arrays.fill((String[]) b, "");
                    System.arraycopy(a, at[0], b, at[1], length);
                    System.arraycopy(a, at[0], a, at[1], length);
                    all = 31 * all + 17 * hash(a, n) + hash(b, n);
                }
            }
            System.out.println(of.getSimpleName() + " " + all);
        }
    }
}
