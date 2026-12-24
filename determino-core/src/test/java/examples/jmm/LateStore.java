package examples.jmm;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import sun.misc.Unsafe;

/**
 * A plain store of 1 to x, then a volatile read and write of y; against a swap of y and a compare-and-set of x from 0 to
 * 2, made by each of the JDK's ways to make one. "0 0 true 1": the store comes after the compare-and-set, though it is before
 * the read that shows its thread was first at y.
 */
public final class LateStore {
    private static final Unsafe UNSAFE;
    private static final long X;
    private static final AtomicIntegerFieldUpdater<LateStore> UPDATER = AtomicIntegerFieldUpdater.newUpdater(LateStore.class, "v");
    private static final VarHandle INTS = MethodHandles.arrayElementVarHandle(int[].class);
    private static final VarHandle BYTES = MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.nativeOrder());

    static {
        try {
            var f = Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            UNSAFE = (Unsafe) f.get(null);
            X = UNSAFE.objectFieldOffset(LateStore.class.getDeclaredField("x"));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    int x;
    volatile int v;

    private LateStore() {}

    public static String run(String kind) throws InterruptedException {
        LateStore s = new LateStore();
        switch (kind) {
            case "atomic" -> {
                AtomicInteger x = new AtomicInteger();
                return race(() -> x.setPlain(1), () -> x.compareAndSet(0, 2), x::get);
            }
            case "reference" -> {
                Integer zero = 0, one = 1, two = 2;
                AtomicReference<Integer> x = new AtomicReference<>(zero);
                return race(() -> x.setPlain(one), () -> x.compareAndSet(zero, two), x::get);
            }
            case "atomic array" -> {
                AtomicIntegerArray x = new AtomicIntegerArray(2);
                return race(() -> x.setPlain(1, 1), () -> x.compareAndSet(1, 0, 2), () -> x.get(1));
            }
            case "updater" -> {
                return race(() -> UPDATER.lazySet(s, 1), () -> UPDATER.compareAndSet(s, 0, 2), () -> s.v);
            }
            case "array" -> {
                int[] x = new int[2];
                return race(() -> x[1] = 1, () -> INTS.compareAndSet(x, 1, 0, 2), () -> x[1]);
            }
            case "unsafe" -> {
                return race(() -> s.x = 1, () -> UNSAFE.compareAndSwapInt(s, X, 0, 2), () -> s.x);
            }
            case "off heap" -> {
                long at = UNSAFE.allocateMemory(8);
                UNSAFE.putInt(at, 0);
                String seen = race(() -> UNSAFE.putInt(at, 1), () -> UNSAFE.compareAndSwapInt(null, at, 0, 2), () -> UNSAFE.getInt(at));
                UNSAFE.freeMemory(at);
                return seen;
            }
            case "bytes" -> {
                byte[] x = new byte[8];
                long at = Unsafe.ARRAY_BYTE_BASE_OFFSET; // A view's handle has no compareAndSet on JDK 25.
                return race(() -> BYTES.set(x, 0, 1), () -> UNSAFE.compareAndSwapInt(x, at, 0, 2), () -> (int) BYTES.get(x, 0));
            }
            default -> throw new IllegalArgumentException(kind);
        }
    }

    private static String race(Runnable store, BooleanSupplier swap, IntSupplier end) throws InterruptedException {
        AtomicInteger y = new AtomicInteger();
        int[] r = new int[2];
        boolean[] swapped = new boolean[1];
        Thread a = new Thread(() -> {
            store.run();
            r[0] = y.get();
            y.set(1);
        });
        Thread b = new Thread(() -> {
            r[1] = y.getAndSet(2);
            swapped[0] = swap.getAsBoolean();
        });
        a.start();
        b.start();
        a.join();
        b.join();
        return r[0] + " " + r[1] + " " + swapped[0] + " " + end.getAsInt();
    }
}
