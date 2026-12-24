package examples;

import java.lang.reflect.Field;
import sun.misc.Unsafe;

/** sun.misc.Unsafe on fields, arrays and raw off-heap memory. */
public class UnsafeModes {
    private static final Unsafe U;
    private static final long COUNT;

    static {
        try {
            Field f = Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            U = (Unsafe) f.get(null);
            COUNT = U.objectFieldOffset(UnsafeModes.class.getDeclaredField("count"));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    int count;

    /** CAS loops on a plain field: no lost updates, and a direct read of the field sees them. */
    public static int counter() throws InterruptedException {
        UnsafeModes m = new UnsafeModes();
        Runnable work = () -> {
            for (int i = 0; i < 10; i++) {
                int v;
                do {
                    v = U.getIntVolatile(m, COUNT);
                } while (!U.compareAndSwapInt(m, COUNT, v, v + 1));
            }
        };
        Thread a = new Thread(work);
        Thread b = new Thread(work);
        a.start();
        b.start();
        a.join();
        b.join();
        return m.count;
    }

    /**
     * Off-heap message passing: data at an address, a flag 8 bytes on. @param ordered whether the
     * flag is published with putOrderedLong / read with getLongVolatile, or plain.
     */
    public static long offHeap(String ordered) throws InterruptedException {
        boolean release = Boolean.parseBoolean(ordered);
        long address = U.allocateMemory(16);
        U.setMemory(address, 16, (byte) 0);
        Thread writer = new Thread(() -> {
            U.putLong(address, 42);
            if (release) {
                U.putOrderedLong(null, address + 8, 1);
            } else {
                U.putLong(address + 8, 1);
            }
        });
        writer.start();
        while ((release ? U.getLongVolatile(null, address + 8) : U.getLong(address + 8)) == 0) {
            Thread.onSpinWait();
        }
        long seen = U.getLong(address);
        writer.join();
        U.freeMemory(address);
        return seen;
    }

    static final Object[] slots = new Object[2];

    /** An ordered store into an array slot publishes a plain field of the object stored. */
    public static String arraySlot() throws InterruptedException {
        long base = U.arrayBaseOffset(Object[].class);
        long scale = U.arrayIndexScale(Object[].class);
        Thread writer = new Thread(() -> {
            StringBuilder sb = new StringBuilder();
            sb.append("hello");
            U.putOrderedObject(slots, base + scale, sb);
        });
        writer.start();
        Object seen;
        while ((seen = U.getObjectVolatile(slots, base + scale)) == null) {
            Thread.onSpinWait();
        }
        writer.join();
        return seen.toString();
    }
}
