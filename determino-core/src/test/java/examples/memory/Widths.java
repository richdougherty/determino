package examples.memory;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Two threads' accesses to the same bytes, each of another width: they race as two of one width do. */
public class Widths {
    private static final VarHandle INTS =
            MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.LITTLE_ENDIAN);
    private static final VarHandle BUFFER_INTS =
            MethodHandles.byteBufferViewVarHandle(int[].class, ByteOrder.LITTLE_ENDIAN);
    private static final VarHandle BUFFER_SHORTS =
            MethodHandles.byteBufferViewVarHandle(short[].class, ByteOrder.LITTLE_ENDIAN);

    private static void both(Runnable one, Runnable other) {
        Thread t = new Thread(one);
        Thread u = new Thread(other);
        t.start();
        u.start();
        try {
            t.join();
            u.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** An int written over bytes that the other thread reads singly. */
    public static String wideStore() {
        byte[] b = new byte[16];
        String[] r = new String[1];
        both(() -> INTS.set(b, 0, 0x01010101), () -> r[0] = b[0] + " " + b[3]);
        return r[0];
    }

    /** A byte written under an int that the other thread reads. */
    public static String wideLoad() {
        byte[] b = new byte[16];
        int[] r = new int[1];
        both(() -> b[2] = 1, () -> r[0] = (int) INTS.get(b, 0));
        return Integer.toHexString(r[0]);
    }

    /** Bytes read singly, while an int over them is swapped. */
    public static String wideSwap() {
        // A view of a heap buffer refuses atomic access from JDK 25.
        ByteBuffer b = Runtime.version().feature() < 25 ? ByteBuffer.allocate(16) : ByteBuffer.allocateDirect(16);
        String[] r = new String[1];
        both(() -> BUFFER_INTS.getAndSet(b, 0, 0x01010101), () -> r[0] = b.get(0) + " " + b.get(3));
        return r[0];
    }

    /** As {@link #wideStore}, outside the heap. */
    public static String direct() {
        ByteBuffer b = ByteBuffer.allocateDirect(16);
        short[] r = new short[1];
        both(() -> BUFFER_INTS.set(b, 0, 0x00010001), () -> r[0] = (short) BUFFER_SHORTS.get(b, 2));
        return "" + r[0];
    }
}
