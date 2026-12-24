package examples.arrays;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Message passing through byte views ({@code MethodHandles.byteArrayViewVarHandle}, {@code byteBufferViewVarHandle}):
 * the flag a long in bytes, stored by a release and loaded by an acquire through a view, the data a plain field; or
 * the data in bytes through a view, plain, the flag a volatile field. Either way the flag is never seen without the
 * data.
 */
public class ViewPublish {
    static final VarHandle LE = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.LITTLE_ENDIAN);
    static final VarHandle BE = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.BIG_ENDIAN);
    static final VarHandle BUFFER = MethodHandles.byteBufferViewVarHandle(long[].class, ByteOrder.nativeOrder());

    static int data;
    static volatile int flag;

    /** {@code how}: {@code le}, {@code be}, {@code heap}, {@code direct} the flag in bytes; {@code dataLe}, {@code dataBe} the data. Prints "flag data". */
    public static String mp(String how) throws InterruptedException {
        byte[] bytes = new byte[16];
        ByteBuffer buffer = how.equals("direct") ? ByteBuffer.allocateDirect(16) : ByteBuffer.allocate(16);
        VarHandle view = switch (how) {
            case "le", "dataLe" -> LE;
            case "be", "dataBe" -> BE;
            default -> BUFFER;
        };
        boolean inBuffer = how.equals("heap") || how.equals("direct");
        Thread w = new Thread(() -> {
            if (how.startsWith("data")) {
                view.set(bytes, 8, 42L);
                flag = 1;
            } else {
                data = 42;
                if (inBuffer) {
                    view.setRelease(buffer, 8, 1L);
                } else {
                    view.setRelease(bytes, 8, 1L);
                }
            }
        });
        w.start();
        long f;
        long d;
        if (how.startsWith("data")) {
            f = flag;
            d = (long) view.get(bytes, 8);
        } else {
            f = inBuffer ? (long) view.getAcquire(buffer, 8) : (long) view.getAcquire(bytes, 8);
            d = data;
        }
        w.join();
        return f + " " + d;
    }

    /**
     * A view's atomics and byte order on one thread. Prints "ok", or what differed. {@code byteArrayAtomics}: whether
     * the JDK running this gives a {@code byte[]} view, and a heap buffer's, atomic access modes ({@code "true"} before
     * JDK 25; from 25 they throw {@code UnsupportedOperationException} and {@code IllegalStateException}, as a copy of
     * the JDK's must too).
     */
    public static String values(String byteArrayAtomics) {
        byte[] b = new byte[16];
        StringBuilder bad = new StringBuilder();
        BE.set(b, 0, 0x0102030405060708L);
        if (b[0] != 1 || b[7] != 8) {
            bad.append("big-endian set; ");
        }
        if (!Boolean.parseBoolean(byteArrayAtomics)) {
            try {
                BE.compareAndSet(b, 0, 0x0102030405060708L, 5L);
                bad.append("byte[] compareAndSet allowed; ");
            } catch (UnsupportedOperationException expected) {
                // as the JDK
            }
            try {
                BUFFER.setVolatile(ByteBuffer.allocate(16), 8, 7L);
                bad.append("heap buffer setVolatile allowed; ");
            } catch (IllegalStateException expected) {
                // as the JDK
            }
            return directBuffer(bad);
        }
        if (!(boolean) BE.compareAndSet(b, 0, 0x0102030405060708L, 5L) || (long) BE.get(b, 0) != 5L || b[7] != 5) {
            bad.append("big-endian compareAndSet; ");
        }
        if ((long) BE.getAndAdd(b, 0, 0x100L) != 5L || (long) LE.get(b, 0) != 0x0501000000000000L) {
            bad.append("big-endian getAndAdd; ");
        }
        if ((long) LE.compareAndExchange(b, 8, 0L, 9L) != 0L || b[8] != 9) {
            bad.append("little-endian compareAndExchange; ");
        }
        try {
            LE.getAcquire(b, 3);
            bad.append("misaligned acquire allowed; ");
        } catch (IllegalStateException expected) {
            // as the JDK
        }
        return buffers(bad);
    }

    private static String buffers(StringBuilder bad) {
        ByteBuffer heap = ByteBuffer.allocate(16);
        BUFFER.setVolatile(heap, 8, 7L);
        if (heap.order(ByteOrder.nativeOrder()).getLong(8) != 7L || (long) BUFFER.getAndAdd(heap, 8, 1L) != 7L || (long) BUFFER.get(heap, 8) != 8L) {
            bad.append("heap buffer; ");
        }
        return directBuffer(bad);
    }

    private static String directBuffer(StringBuilder bad) {
        byte[] b = new byte[16];
        ByteBuffer direct = ByteBuffer.allocateDirect(16);
        BUFFER.setRelease(direct, 0, 3L);
        if ((long) BUFFER.getAcquire(direct, 0) != 3L || !(boolean) BUFFER.compareAndSet(direct, 0, 3L, 4L) || direct.order(ByteOrder.nativeOrder()).getLong(0) != 4L) {
            bad.append("direct buffer; ");
        }
        try {
            LE.get(b, 9);
            bad.append("out of bounds allowed; ");
        } catch (IndexOutOfBoundsException expected) {
            // as the JDK
        }
        return bad.length() == 0 ? "ok" : bad.toString().trim();
    }
}
