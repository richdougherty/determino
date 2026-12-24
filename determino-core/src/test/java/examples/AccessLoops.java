package examples;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;
import sun.misc.Unsafe;

/** One thread that counts to {@link #TIMES} with a compare-and-set and a volatile read a time, on each kind of variable. */
public class AccessLoops {
    /** Each time is two accesses. */
    public static final int TIMES = 5_000;

    volatile int v;

    private static final VarHandle ELEMENT = MethodHandles.arrayElementVarHandle(int[].class);
    private static final VarHandle V;
    private static final AtomicIntegerFieldUpdater<AccessLoops> UPDATER =
            AtomicIntegerFieldUpdater.newUpdater(AccessLoops.class, "v");
    private static final Unsafe UNSAFE;
    private static final long OFFSET;

    static {
        try {
            V = MethodHandles.lookup().findVarHandle(AccessLoops.class, "v", int.class);
            Field f = Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            UNSAFE = (Unsafe) f.get(null);
            OFFSET = UNSAFE.objectFieldOffset(AccessLoops.class.getDeclaredField("v"));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    public static int atomic() {
        AtomicInteger a = new AtomicInteger();
        for (int i = 0; i < TIMES; i++) {
            a.compareAndSet(a.get(), i + 1);
        }
        return a.get();
    }

    public static int updater() {
        AccessLoops a = new AccessLoops();
        for (int i = 0; i < TIMES; i++) {
            UPDATER.compareAndSet(a, UPDATER.get(a), i + 1);
        }
        return a.v;
    }

    public static int fieldHandle() {
        AccessLoops a = new AccessLoops();
        for (int i = 0; i < TIMES; i++) {
            V.compareAndSet(a, (int) V.getVolatile(a), i + 1);
        }
        return a.v;
    }

    public static int elementHandle() {
        int[] a = new int[2];
        for (int i = 0; i < TIMES; i++) {
            ELEMENT.compareAndSet(a, 1, (int) ELEMENT.getVolatile(a, 1), i + 1);
        }
        return a[1];
    }

    public static int unsafe() {
        AccessLoops a = new AccessLoops();
        for (int i = 0; i < TIMES; i++) {
            UNSAFE.compareAndSwapInt(a, OFFSET, UNSAFE.getIntVolatile(a, OFFSET), i + 1);
        }
        return a.v;
    }
}
