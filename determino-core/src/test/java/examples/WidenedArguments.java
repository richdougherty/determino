package examples;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** VarHandles called with arguments of narrower types than their own, or for results of wider ones: Java widens them at the call. */
public class WidenedArguments {
    float f;
    long l;
    static double d;
    static final VarHandle F, L, D;
    static final VarHandle FLOATS = MethodHandles.arrayElementVarHandle(float[].class);
    static final VarHandle SHORTS = MethodHandles.arrayElementVarHandle(short[].class);

    static {
        try {
            MethodHandles.Lookup lookup = MethodHandles.lookup();
            F = lookup.findVarHandle(WidenedArguments.class, "f", float.class);
            L = lookup.findVarHandle(WidenedArguments.class, "l", long.class);
            D = lookup.findStaticVarHandle(WidenedArguments.class, "d", double.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** A view of {@code buffer} as {@code type}s: written, compared and exchanged with narrower types, and read at an index that is a char. */
    private static String view(Class<?> type, ByteOrder order, ByteBuffer buffer) {
        VarHandle v = MethodHandles.byteBufferViewVarHandle(type, order);
        int at = buffer.alignmentOffset(0, 8);
        v.set(buffer, at, 1);
        boolean plain = v.compareAndSet(buffer, at, 1, 2);
        Object seen = v.compareAndExchange(buffer, at, 2, 'a');
        Object swapped = v.getAndSet(buffer, at, (short) 7);
        v.setVolatile(buffer, at, (byte) 9);
        return plain + " " + seen + " " + swapped + " " + v.getVolatile(buffer, (char) at);
    }

    public static String results() {
        char[] chars = {'a', 'b'};
        VarHandle c = MethodHandles.arrayElementVarHandle(char[].class);
        int i = (int) c.get(chars, 0);
        long l = (long) c.getVolatile(chars, 1);
        float f = (float) c.getAndSet(chars, 0, 'c');
        double d = (double) c.getAcquire(chars, 0);
        double fromFloat = (double) FLOATS.get(new float[] {1.5f}, 0);
        int fromShort = (int) SHORTS.getAndAdd(new short[] {-3}, 0, (short) 1);
        return i + " " + l + " " + f + " " + d + " " + fromFloat + " " + fromShort;
    }

    public static String all() {
        StringBuilder out = new StringBuilder();
        WidenedArguments o = new WidenedArguments();
        F.set(o, 1);
        out.append(F.compareAndSet(o, 1, 2)).append(' ').append(o.f).append(' ').append(F.getAndSet(o, 'a')).append(' ').append(o.f);
        F.setVolatile(o, 3L);
        out.append(' ').append(F.getAndAdd(o, 1)).append(' ').append(o.f).append("; ");
        L.setRelease(o, 5);
        out.append(L.compareAndExchange(o, 5, 'b')).append(' ').append(o.l).append(' ').append(L.getAndAdd(o, 1)).append(' ').append(o.l).append("; ");
        D.setOpaque(4);
        out.append(D.compareAndSet(4f, 6L)).append(' ').append(d).append("; ");
        float[] floats = new float[2];
        FLOATS.set(floats, (byte) 1, 1);
        FLOATS.compareAndSet(floats, (short) 1, 1, 2);
        short[] shorts = new short[1];
        SHORTS.setVolatile(shorts, 0, (byte) 3);
        out.append(floats[1]).append(' ').append(FLOATS.getAndSet(floats, 1, 5)).append(' ').append(floats[1]).append(' ').append(shorts[0]);
        for (Class<?> type : new Class<?>[] {float[].class, double[].class, long[].class, int[].class}) {
            for (ByteOrder order : new ByteOrder[] {ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN}) {
                out.append("; ").append(view(type, order, ByteBuffer.allocateDirect(32)));
            }
        }
        VarHandle bytes = MethodHandles.byteArrayViewVarHandle(double[].class, ByteOrder.BIG_ENDIAN);
        byte[] b = new byte[16];
        bytes.set(b, (byte) 3, 2);
        return out.append("; ").append(bytes.get(b, 3)).toString();
    }
}
