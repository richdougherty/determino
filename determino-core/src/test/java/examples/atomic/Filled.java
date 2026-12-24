package examples.atomic;

import java.lang.reflect.Field;
import sun.misc.Unsafe;

/** Memory filled, and accessed as addresses, through {@code sun.misc.Unsafe}, while another thread reads it. */
public final class Filled {
    private Filled() {}

    private static final Unsafe UNSAFE = unsafe();

    private static Unsafe unsafe() {
        try {
            Field f = Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            return (Unsafe) f.get(null);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    public static String array() throws InterruptedException {
        byte[] b = new byte[8];
        Thread t = new Thread(() -> UNSAFE.setMemory(b, Unsafe.ARRAY_BYTE_BASE_OFFSET, 8, (byte) 1));
        t.start();
        int seen = b[0];
        t.join();
        return seen + " then " + b[7];
    }

    public static String offHeap() throws InterruptedException {
        long a = UNSAFE.allocateMemory(8);
        Thread t = new Thread(() -> UNSAFE.setMemory(a, 8, (byte) 1));
        t.start();
        int seen = UNSAFE.getByte(a);
        t.join();
        String s = seen + " then " + UNSAFE.getByte(a + 7);
        UNSAFE.freeMemory(a);
        return s;
    }

    public static String address() throws InterruptedException {
        long a = UNSAFE.allocateMemory(8);
        Thread t = new Thread(() -> UNSAFE.putAddress(a, 1));
        t.start();
        long seen = UNSAFE.getAddress(a);
        t.join();
        String s = seen + " then " + UNSAFE.getLong(a);
        UNSAFE.freeMemory(a);
        return s;
    }

    /** Whether memory given back dirty comes again clean. */
    public static boolean clean() {
        long sum = 0;
        for (int i = 0; i < 20; i++) {
            long a = UNSAFE.allocateMemory(256);
            for (int k = 0; k < 256; k++) {
                sum += UNSAFE.getByte(a + k);
            }
            UNSAFE.setMemory(a, 256, (byte) 7);
            UNSAFE.freeMemory(a);
        }
        return sum == 0;
    }
}
