package examples.jdk;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;

/** Two NaNs of different bits: what compares or changes memory goes by the bits, not as {@code Float.equals} has it. */
public class NanBits {
    static final float F1 = Float.intBitsToFloat(0x7fc00001), F2 = Float.intBitsToFloat(0x7fc00002);
    static final double D1 = Double.longBitsToDouble(0x7ff8000000000001L), D2 = Double.longBitsToDouble(0x7ff8000000000002L);

    float f = F1;
    double d = D1;

    static final VarHandle F, D, FS = MethodHandles.arrayElementVarHandle(float[].class);
    static final sun.misc.Unsafe UNSAFE;

    static {
        try {
            F = MethodHandles.lookup().findVarHandle(NanBits.class, "f", float.class);
            D = MethodHandles.lookup().findVarHandle(NanBits.class, "d", double.class);
            Field u = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            u.setAccessible(true);
            UNSAFE = (sun.misc.Unsafe) u.get(null);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    static String bits(float x) {
        return Integer.toHexString(Float.floatToRawIntBits(x));
    }

    static String bits(double x) {
        return Long.toHexString(Double.doubleToRawLongBits(x));
    }

    public static String fields() {
        NanBits n = new NanBits();
        boolean other = F.compareAndSet(n, F2, 1f), otherToo = D.compareAndSet(n, D2, 1d);
        String kept = bits(n.f) + " " + bits(n.d);
        String seen = bits((float) F.compareAndExchange(n, F1, F2)) + " " + bits((double) D.compareAndExchange(n, D1, D2));
        return other + " " + otherToo + " " + kept + " " + seen + " " + bits(n.f) + " " + bits(n.d);
    }

    public static String elements() {
        float[] a = {F1};
        return FS.compareAndSet(a, 0, F2, 1f) + " " + bits(a[0]) + " " + FS.compareAndSet(a, 0, F1, F2) + " " + bits(a[0]);
    }

    /** The change is made in memory, past the model, which then looks whether the element changed. */
    public static String filled() {
        float[] a = {F1};
        String before = bits(a[0]);
        UNSAFE.setMemory(a, UNSAFE.arrayBaseOffset(float[].class), 2, (byte) 5);
        return before + " " + bits(a[0]);
    }
}
