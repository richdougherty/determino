package examples.machine;

import java.lang.reflect.Field;
import sun.misc.Unsafe;

/**
 * A write through {@code Unsafe} to a field of a JDK object the JVM shares: the {@code Integer} cache's 7. The run
 * refuses it: the object is the host's, and the write would outlive the run. A read of the same field runs.
 */
public class UnsafeIntegerCache {
    static final Unsafe U;

    static {
        Unsafe u;
        try {
            Field f = Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            u = (Unsafe) f.get(null);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
        U = u;
    }

    public static void main(String[] args) throws Exception {
        String op = args[0];
        long value = U.objectFieldOffset(Integer.class.getDeclaredField("value"));
        Integer target = Integer.valueOf(Integer.parseInt(args[1]));
        switch (op) {
            case "read" -> System.out.println("read " + U.getInt(target, value));
            case "write" -> {
                U.putInt(target, value, 99);
                System.out.println("wrote, now " + target);
            }
            case "cas" -> {
                U.compareAndSwapInt(target, value, target, 99);
                System.out.println("swapped, now " + target);
            }
            case "getAndSet" -> System.out.println("was " + U.getAndSetInt(target, value, 99) + ", now " + target);
            default -> throw new IllegalArgumentException(op);
        }
    }
}
