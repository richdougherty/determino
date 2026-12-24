package examples.arrays;

import java.lang.reflect.Field;
import java.util.Arrays;

/** {@code Unsafe.copyMemory} within one array, to a higher offset that overlaps the source: copied as memmove does. */
public class OverlappingCopyMemory {
    @SuppressWarnings("deprecation")
    public static void main(String[] args) throws Exception {
        Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        sun.misc.Unsafe u = (sun.misc.Unsafe) f.get(null);
        long base = u.arrayBaseOffset(byte[].class);
        byte[] a = {1, 2, 3, 4};
        u.copyMemory(a, base, a, base + 1, 3);
        byte[] b = {1, 2, 3, 4};
        u.copyMemory(b, base + 1, b, base, 3);
        System.out.println(Arrays.toString(a) + " " + Arrays.toString(b));
    }
}
