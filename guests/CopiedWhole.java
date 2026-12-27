import java.util.Arrays;

/** Copies of all kinds: to another array, within one up and down, none, of objects, and those that fail. */
public class CopiedWhole {
    public static void main(String[] args) {
        long[] longs = {1, 2, 3, 4, 5, 6};
        System.arraycopy(longs, 0, longs, 2, 4);
        System.out.println(Arrays.toString(longs));
        System.arraycopy(longs, 1, longs, 0, 5);
        System.out.println(Arrays.toString(longs));
        char[] chars = "abcdefgh".toCharArray(), others = new char[9];
        System.arraycopy(chars, 3, others, 1, 5);
        System.arraycopy(chars, 8, others, 9, 0);
        System.out.println(Arrays.toString(others).replace('\0', '-'));
        System.out.println(Arrays.toString(new boolean[] {true, false, true}.clone()));
        System.out.println(Arrays.toString(Arrays.copyOf(new double[] {0.5, -1.5}, 3)));
        Object[] objects = {"a", 1, "b"};
        String[] texts = new String[3];
        fails(() -> System.arraycopy(objects, 0, texts, 0, 3));
        System.out.println(Arrays.toString(texts));
        fails(() -> System.arraycopy(chars, 4, others, 0, 5));
        fails(() -> System.arraycopy(chars, 0, longs, 0, 1));
        fails(() -> System.arraycopy(null, 0, longs, 0, 1));
    }

    static void fails(Runnable copy) {
        try {
            copy.run();
        } catch (RuntimeException e) {
            System.out.println(e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }
}
