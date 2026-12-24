package examples.memory;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import sun.misc.Unsafe;

/** Threads that share memory outside the heap, allocated by the run: where the host puts it is no part of the run. */
public final class OffHeap {
    private OffHeap() {}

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

    /** Two threads each add one to a counter, and may lose one. */
    public static String lostUpdate() throws InterruptedException {
        long a = UNSAFE.allocateMemory(8);
        Runnable add = () -> UNSAFE.putInt(a, UNSAFE.getInt(a) + 1);
        Thread t = new Thread(add);
        Thread u = new Thread(add);
        t.start();
        u.start();
        t.join();
        u.join();
        String s = "" + UNSAFE.getInt(a);
        UNSAFE.freeMemory(a);
        return s;
    }

    /** As {@link #lostUpdate}, after each thread has added to a counter of its own, which races with nothing. */
    public static String ownThenShared() throws InterruptedException {
        long a = UNSAFE.allocateMemory(24);
        Thread t = new Thread(() -> twice(a, a + 8));
        Thread u = new Thread(() -> twice(a, a + 16));
        t.start();
        u.start();
        t.join();
        u.join();
        String s = UNSAFE.getInt(a) + " " + UNSAFE.getInt(a + 8) + " " + UNSAFE.getInt(a + 16);
        UNSAFE.freeMemory(a);
        return s;
    }

    private static void twice(long shared, long own) {
        UNSAFE.putInt(own, UNSAFE.getInt(own) + 1);
        UNSAFE.putInt(shared, UNSAFE.getInt(shared) + 1);
    }

    private static final VarHandle INTS =
            MethodHandles.byteBufferViewVarHandle(int[].class, ByteOrder.nativeOrder());

    /** As {@link #lostUpdate}, in a direct buffer, given back by hand as Netty does. */
    public static String direct() throws InterruptedException {
        ByteBuffer b = ByteBuffer.allocateDirect(64);
        String s = lostUpdate(b);
        UNSAFE.invokeCleaner(b);
        return s;
    }

    /** As {@link #direct}, in a mapped file. */
    public static String mapped() throws Exception {
        try (FileChannel f = FileChannel.open(Path.of("mapped"), StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            return lostUpdate(f.map(FileChannel.MapMode.READ_WRITE, 0, 64));
        }
    }

    private static String lostUpdate(ByteBuffer b) throws InterruptedException {
        Runnable add = () -> INTS.set(b, 0, (int) INTS.get(b, 0) + 1);
        Thread t = new Thread(add);
        Thread u = new Thread(add);
        t.start();
        u.start();
        t.join();
        u.join();
        return "" + (int) INTS.get(b, 0);
    }

    /** As {@link #again}, in direct buffers. */
    public static String directAgain() throws InterruptedException {
        ByteBuffer a = ByteBuffer.allocateDirect(64);
        INTS.set(a, 0, 7);
        UNSAFE.invokeCleaner(a);
        ByteBuffer b = ByteBuffer.allocateDirect(64);
        Thread t = new Thread(() -> INTS.set(b, 0, 5));
        t.start();
        int seen = (int) INTS.get(b, 0);
        t.join();
        UNSAFE.invokeCleaner(b);
        return "" + seen;
    }

    /** A block made larger, wherever the host then has it: what it held, and zeros after. */
    public static String grown() {
        long a = UNSAFE.allocateMemory(8);
        UNSAFE.putLong(a, 7);
        a = UNSAFE.reallocateMemory(a, 4096);
        long rest = 0;
        for (int i = 8; i < 4096; i += 8) {
            rest |= UNSAFE.getLong(a + i);
        }
        String s = UNSAFE.getLong(a) + " then " + rest;
        UNSAFE.freeMemory(a);
        return s;
    }

    /** A block written and given back, then one, mostly in its place, that is new memory: a thread writes there too. */
    public static String again() throws InterruptedException {
        long a = UNSAFE.allocateMemory(8);
        UNSAFE.putInt(a, 7);
        UNSAFE.freeMemory(a);
        long b = UNSAFE.allocateMemory(8);
        Thread t = new Thread(() -> UNSAFE.putInt(b, 5));
        t.start();
        int seen = UNSAFE.getInt(b);
        t.join();
        UNSAFE.freeMemory(b);
        return "" + seen;
    }
}
