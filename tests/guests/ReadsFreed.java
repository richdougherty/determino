import java.lang.reflect.Field;
import sun.misc.Unsafe;

/** One method reads, and one writes, memory outside the heap that was freed. */
public class ReadsFreed {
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

    static int reads(long at) {
        return U.getInt(at);
    }

    static void writes(long at) {
        U.putInt(at, 7);
    }

    public static void main(String[] args) {
        long at = U.allocateMemory(64);
        writes(at);
        System.out.println(reads(at));
        U.freeMemory(at);
        if (args.length > 0) {
            writes(at);
        }
        System.out.println(reads(at));
    }
}
