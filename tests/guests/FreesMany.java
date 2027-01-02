import java.lang.reflect.Field;
import sun.misc.Unsafe;

/**
 * Allocates and frees so many blocks outside the heap, has the heap collected, and then reads from the first of them
 * or, with "last", from the last.
 */
public class FreesMany {
    static final Unsafe U = unsafe();

    static Unsafe unsafe() {
        try {
            Field f = Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            return (Unsafe) f.get(null);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    public static void main(String[] args) {
        int count = Integer.parseInt(args[0]);
        long first = 0;
        long last = 0;
        for (int i = 0; i < count; i++) {
            last = U.allocateMemory(4096);
            U.putInt(last, i);
            first = first == 0 ? last : first;
            U.freeMemory(last);
        }
        System.gc();
        System.out.println("freed " + count);
        System.out.println(U.getInt(args.length > 1 ? last : first));
    }
}
